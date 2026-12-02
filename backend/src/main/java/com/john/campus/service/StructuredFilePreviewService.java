package com.john.campus.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.stream.XMLStreamException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 只生成正文、幻灯片文字、工作表名称或归档目录。 */
@Component
public class StructuredFilePreviewService {

    private static final Logger log = LoggerFactory.getLogger(StructuredFilePreviewService.class);
    private static final Set<String> PARSED = Set.of("docx", "pptx", "xlsx", "zip", "rar");
    private static final Set<String> DOWNLOAD_ONLY = Set.of("doc", "ppt", "xls", "7z");
    private static final int MAX_ARCHIVE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_ZIP_ENTRIES = 1024;
    private static final int MAX_ZIP_DIRECTORY_BYTES = 2 * 1024 * 1024;
    private static final int ZIP_END_BYTES = 22;
    private static final int ZIP64_LOCATOR_BYTES = 20;
    private static final int ZIP_CENTRAL_HEADER_BYTES = 46;
    static final int MAX_DIRECTORY_ITEMS = 200;
    private final Semaphore slots = new Semaphore(3);

    boolean supports(String format) {
        return format != null && (PARSED.contains(format) || DOWNLOAD_ONLY.contains(format));
    }

    boolean needsFile(String format) {
        return PARSED.contains(format);
    }

    Preview describeDownload(String format) {
        return Preview.unavailable(format, switch (format) {
            case "doc" -> "旧版 Word 文件可下载查看，转换为 DOCX 后可预览正文。";
            case "ppt" -> "旧版 PowerPoint 文件可下载查看，转换为 PPTX 后可预览文字。";
            case "xls" -> "旧版 Excel 文件可下载查看，转换为 XLSX 后可预览工作表目录。";
            default -> "7Z 文件可下载后查看。";
        });
    }

    Preview inspect(String format, InputStream source, long size) {
        try (source) {
            if (size > MAX_ARCHIVE_BYTES) return tooLarge(format);
            if (!slots.tryAcquire()) return Preview.unavailable(format, "文件预览繁忙，可以稍后重试或下载原件。");
            try {
                return inspectInSlot(format, source);
            } finally {
                slots.release();
            }
        } catch (IOException ex) {
            return Preview.unavailable(format, "暂时无法读取文件内容，可以下载原件。");
        }
    }

    private Preview inspectInSlot(String format, InputStream source) throws IOException {
        Path temporary = Files.createTempFile("campushub-preview-", ".data");
        try {
            try (var output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[8192];
                int total = 0;
                int count;
                while ((count = source.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_ARCHIVE_BYTES) return tooLarge(format);
                    output.write(buffer, 0, count);
                }
            }
            if ("rar".equals(format)) return RarPreviewReader.read(temporary);
            if (!hasBoundedZipDirectory(temporary)) {
                return Preview.unavailable(format, "压缩目录无法预览，可能已损坏、分卷或超出预览限制。");
            }
            try (ZipFile zip = new ZipFile(temporary.toFile())) {
                if (zip.size() > MAX_ZIP_ENTRIES) return tooLarge(format);
                if ("zip".equals(format)) return listZip(zip);
                Set<String> names = new HashSet<>();
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    if (!names.add(entries.nextElement().getName())) throw new IOException("Duplicate part");
                }
                return OfficePreviewReader.read(format, zip);
            }
        } catch (IOException | XMLStreamException | IllegalArgumentException ex) {
            return Preview.unavailable(format, "文件内容无法预览，可能已加密、损坏或超出解析限制。");
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ex) {
                log.warn("Could not remove a temporary preview file", ex);
            }
        }
    }

    // 在 ZipFile 构建索引前验证单卷 ZIP 的中央目录大小和真实条目数。
    private static boolean hasBoundedZipDirectory(Path path) throws IOException {
        try (var zip = new RandomAccessFile(path.toFile(), "r")) {
            long tailStart = Math.max(0, zip.length() - ZIP_END_BYTES - 0xffff);
            byte[] tail = new byte[(int) (zip.length() - tailStart)];
            zip.seek(tailStart);
            zip.readFully(tail);
            ByteBuffer end = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
            for (int index = tail.length - ZIP_END_BYTES; index >= 0; index--) {
                if (end.getInt(index) != 0x06054b50) continue;
                // ZipFile 可以接受额外尾部数据及 ZIP64，预览只索引能够无歧义验证的目录。
                if (unsignedShort(end, index + 20) != tail.length - index - ZIP_END_BYTES) return false;
                int records = unsignedShort(end, index + 10);
                long directorySize = Integer.toUnsignedLong(end.getInt(index + 12));
                long directoryStart = Integer.toUnsignedLong(end.getInt(index + 16));
                long endOffset = tailStart + index;
                if (end.getInt(index + 4) != 0 || unsignedShort(end, index + 8) != records
                        || records > MAX_ZIP_ENTRIES || directorySize > MAX_ZIP_DIRECTORY_BYTES
                        || directoryStart + directorySize != endOffset) return false;
                if (endOffset >= ZIP64_LOCATOR_BYTES) {
                    zip.seek(endOffset - ZIP64_LOCATOR_BYTES);
                    if (zip.readInt() == 0x504b0607) return false;
                }
                return matchesDirectory(zip, directoryStart, endOffset, records);
            }
            return false;
        }
    }

    private static boolean matchesDirectory(RandomAccessFile zip, long position, long end, int records) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(ZIP_CENTRAL_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (int index = 0; index < records; index++) {
            if (end - position < ZIP_CENTRAL_HEADER_BYTES) return false;
            zip.seek(position);
            zip.readFully(header.array());
            if (header.getInt(0) != 0x02014b50) return false;
            position += ZIP_CENTRAL_HEADER_BYTES + unsignedShort(header, 28)
                    + unsignedShort(header, 30) + unsignedShort(header, 32);
        }
        return position == end;
    }

    private static int unsignedShort(ByteBuffer bytes, int offset) {
        return Short.toUnsignedInt(bytes.getShort(offset));
    }

    private static Preview listZip(ZipFile zip) {
        List<ArchiveItem> items = new ArrayList<>();
        var entries = zip.entries();
        while (entries.hasMoreElements() && items.size() < MAX_DIRECTORY_ITEMS) {
            ZipEntry entry = entries.nextElement();
            items.add(ArchiveItem.of(entry.getName(), entry.getSize(), entry.isDirectory()));
        }
        return new Preview("zip", List.of(), items, entries.hasMoreElements(), null);
    }

    private static Preview tooLarge(String format) {
        return Preview.unavailable(format, "文件超出在线预览的大小或条目限制，可以下载原件查看。");
    }

    public record Preview(String format, List<Section> sections, List<ArchiveItem> entries, boolean truncated, String message) {
        static Preview unavailable(String format, String message) {
            return new Preview(format, List.of(), List.of(), false, message);
        }
    }

    public record Section(String title, String text) {
    }

    public record ArchiveItem(String name, Long size, boolean directory) {
        static ArchiveItem of(String name, long size, boolean directory) {
            StringBuilder safe = new StringBuilder();
            name.codePoints().limit(512).forEach(cp -> {
                if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT) safe.append('\uFFFD');
                else safe.appendCodePoint(cp);
            });
            if (name.length() > safe.length()) safe.append('…');
            return new ArchiveItem(safe.toString(), size < 0 || directory ? null : size, directory);
        }
    }
}
