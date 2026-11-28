package com.john.campus.service;

import com.github.junrar.Archive;
import com.github.junrar.ArchiveOptions;
import com.github.junrar.exception.RarException;
import com.github.junrar.io.SeekableReadOnlyByteChannel;
import com.github.junrar.rarfile.FileHeader;
import com.github.junrar.rarfile.rar5.Rar5MainHeader;
import com.github.junrar.volume.Volume;
import com.john.campus.service.StructuredFilePreviewService.ArchiveItem;
import com.john.campus.service.StructuredFilePreviewService.Preview;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.List;

/** 只读取 RAR 头，不解压条目，不解析磁盘上的相邻分卷。 */
final class RarPreviewReader {

    private RarPreviewReader() {
    }

    static Preview read(Path temporary) throws IOException {
        try (var file = new RandomAccessFile(temporary.toFile(), "r")) {
            long length = file.length();
            HeaderChannel channel = new HeaderChannel(file, length);
            try (var archive = new Archive((current, last) -> last == null ? new Volume() {
                @Override public SeekableReadOnlyByteChannel getChannel() { return channel; }
                @Override public long getLength() { return length; }
                @Override public Archive getArchive() { return current; }
            } : null, ArchiveOptions.builder().build())) {
                if (archive.isPasswordProtected() || multiVolume(archive)) return unavailable();
                List<FileHeader> headers = archive.getFileHeaders();
                if (archive.hasBrokenHeaders() || headers.stream().anyMatch(header -> header.isSplitBefore() || header.isSplitAfter())) {
                    return unavailable();
                }
                var items = headers.stream().limit(StructuredFilePreviewService.MAX_DIRECTORY_ITEMS)
                        .map(header -> ArchiveItem.of(header.getFileName(), header.getFullUnpackSize(), header.isDirectory()))
                        .toList();
                return new Preview("rar", List.of(), items, items.size() < headers.size(), null);
            } catch (RarException ex) {
                return unavailable();
            }
        }
    }

    private static boolean multiVolume(Archive archive) {
        var legacy = archive.getMainHeader();
        return (legacy != null && legacy.isMultiVolume())
                || archive.getHeaders().stream().anyMatch(header -> header instanceof Rar5MainHeader main && main.isVolume());
    }

    private static Preview unavailable() {
        return Preview.unavailable("rar", "RAR 目录无法读取，可能已加密、分卷、损坏或超出解析限制。");
    }

    private static final class HeaderChannel implements SeekableReadOnlyByteChannel {
        private final RandomAccessFile file;
        private final long length;
        private int remainingBytes = 2 * 1024 * 1024;
        private int remainingOperations = 16_384;

        private HeaderChannel(RandomAccessFile file, long length) {
            this.file = file;
            this.length = length;
        }

        private void charge(int bytes) throws IOException {
            remainingBytes -= bytes;
            if (--remainingOperations < 0 || remainingBytes < 0) throw new IOException("RAR header budget exceeded");
        }

        @Override public long getPosition() throws IOException {
            charge(0);
            return file.getFilePointer();
        }

        @Override public void setPosition(long position) throws IOException {
            charge(0);
            if (position < 0 || position > length) throw new IOException("RAR header offset out of range");
            file.seek(position);
        }

        @Override public int read() throws IOException {
            charge(1);
            return file.read();
        }

        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
            charge(count);
            return file.read(bytes, offset, count);
        }

        @Override public int readFully(byte[] bytes, int count) throws IOException {
            charge(count);
            file.readFully(bytes, 0, count);
            return count;
        }

        @Override public void close() throws IOException {
            file.close();
        }
    }
}
