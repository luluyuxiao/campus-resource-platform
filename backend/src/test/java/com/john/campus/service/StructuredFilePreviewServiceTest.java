package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.john.campus.service.StructuredFilePreviewService.ArchiveItem;
import com.john.campus.service.StructuredFilePreviewService.Section;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class StructuredFilePreviewServiceTest {
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String P = "http://schemas.openxmlformats.org/presentationml/2006/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PACKAGE_R = "http://schemas.openxmlformats.org/package/2006/relationships";
    // 自制的最小单文件 RAR4/RAR5（store 方法），目录另用 bsdtar 核对。
    static final byte[] RAR5 = HexFormat.of().parseHex("526172211a070100c51a3332030100002b33ce821f0202170417a483029a930e82000110e8afbee7a88be7ac94e8aeb02e74787463616d707573206172636869766520666978747572650a19b23a3503050000");
    private static final byte[] RAR4 = HexFormat.of().parseHex("526172211a0700cf907300000d000000000000007ce27400802b001700000017000000039a930e820000000014300b00a48100006c6563747572652e74787463616d707573206172636869766520666978747572650ac43d7b00400700");
    private final StructuredFilePreviewService previews = new StructuredFilePreviewService();

    @Test
    void wordRendersParagraphsAsTextWithoutInterpretingMarkup() throws IOException {
        byte[] docx = zip(Map.of("word/document.xml", """
                <w:document xmlns:w="%s"><w:body>
                <w:p><w:r><w:t>课程 &lt;b&gt;笔记&lt;/b&gt;</w:t></w:r></w:p>
                <w:p><w:r><w:t>第二段</w:t></w:r></w:p>
                </w:body></w:document>""".formatted(W)));
        var result = preview("docx", docx);
        assertThat(result.sections()).containsExactly(new Section("正文", "课程 <b>笔记</b>\n第二段"));
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void slidesFollowManifestOrderInsteadOfEntryNumber() throws IOException {
        byte[] pptx = zip(Map.of(
                "ppt/presentation.xml", """
                        <p:presentation xmlns:p="%s" xmlns:r="%s"><p:sldIdLst>
                          <p:sldId r:id="id2"/><p:sldId r:id="id1"/>
                        </p:sldIdLst></p:presentation>""".formatted(P, R),
                "ppt/_rels/presentation.xml.rels", """
                        <Relationships xmlns="%s">
                         <Relationship Id="id1" Type="%s/slide" Target="slides/slide1.xml"/>
                         <Relationship Id="id2" Type="%s/slide" Target="/ppt/slides/slide2.xml"/>
                        </Relationships>""".formatted(PACKAGE_R, R, R),
                "ppt/slides/slide1.xml", slide("后放这页"),
                "ppt/slides/slide2.xml", slide("先放这页")));
        assertThat(preview("pptx", pptx).sections())
                .containsExactly(new Section("幻灯片 1", "先放这页"), new Section("幻灯片 2", "后放这页"));
    }

    @Test
    void excelShowsWorksheetDirectory() throws IOException {
        byte[] xlsx = zip(Map.of("xl/workbook.xml", """
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheets>
                <sheet name="第一学期"/><sheet name="第二学期"/>
                </sheets></workbook>"""));
        assertThat(preview("xlsx", xlsx).sections())
                .containsExactly(new Section("第一学期", ""), new Section("第二学期", ""));
    }

    @Test
    void doesNotInterpretDtdOrOversizedXml() throws IOException {
        byte[] entity = zip(Map.of("word/document.xml", """
                <!DOCTYPE x [<!ENTITY value "should not be expanded">]>
                <w:document xmlns:w="%s"><w:t>&value;</w:t></w:document>""".formatted(W)));
        assertThat(preview("docx", entity).sections()).isEmpty();
        assertThat(preview("docx", entity).message()).isNotBlank();

        byte[] oversized = zip(Map.of("word/document.xml", "x".repeat(1024 * 1024 + 1)));
        assertThat(preview("docx", oversized).message()).isNotBlank();
    }

    @Test
    void zipAndBothRarGenerationsDisplayNamesAndSize() throws IOException {
        var zip = preview("zip", zip(Map.of("notes/", "", "notes/课程.txt", "内容")));
        assertThat(zip.entries()).containsExactlyInAnyOrder(new ArchiveItem("notes/", null, true),
                new ArchiveItem("notes/课程.txt", 6L, false));
        assertThat(preview("rar", RAR4).entries()).containsExactly(new ArchiveItem("lecture.txt", 23L, false));
        assertThat(preview("rar", RAR5).entries()).containsExactly(new ArchiveItem("课程笔记.txt", 23L, false));
    }

    @Test
    void rejectsRarVolumesEvenWhenNoEntryIsSplit() {
        byte[] volume = RAR5.clone();
        volume[15] = 1; // RAR5 主归档头的 volume 标志。
        CRC32 header = new CRC32();
        header.update(volume, 12, 4);
        ByteBuffer.wrap(volume).order(ByteOrder.LITTLE_ENDIAN).putInt(8, (int) header.getValue());

        var result = preview("rar", volume);
        assertThat(result.entries()).isEmpty();
        assertThat(result.message()).contains("分卷");
    }

    @Test
    void directoryLimitsApplyBeforeZipFileIndexesTheArchive() throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        for (int index = 0; index < 201; index++) files.put(index + ".txt", "");
        var partial = preview("zip", zip(files));
        assertThat(partial.entries()).hasSize(200);
        assertThat(partial.truncated()).isTrue();

        for (int index = 201; index < 1025; index++) files.put(index + ".txt", "");
        var tooMany = preview("zip", zip(files));
        assertThat(tooMany.entries()).isEmpty();
        assertThat(tooMany.message()).contains("限制");
    }

    @Test
    void zipWithAmbiguousEndSignatureInCommentUsesDownloadFallback() throws IOException {
        byte[] ordinary = zip(Map.of("note.txt", "note"));
        byte[] withComment = java.util.Arrays.copyOf(ordinary, ordinary.length + 30);
        ByteBuffer view = ByteBuffer.wrap(withComment).order(ByteOrder.LITTLE_ENDIAN);
        view.putShort(ordinary.length - 2, (short) 30);
        view.putInt(ordinary.length, 0x06054b50);

        var result = preview("zip", withComment);
        assertThat(result.entries()).isEmpty();
        assertThat(result.message()).contains("无法预览");
    }

    @Test
    void malformedAndOversizedContainersHaveDownloadFallback() {
        var malformed = preview("rar", new byte[]{0x52, 0x61, 0x72});
        assertThat(malformed.message()).isNotBlank();
        assertThat(malformed.entries()).isEmpty();

        var large = previews.inspect("zip", new ByteArrayInputStream(new byte[0]), 33L * 1024 * 1024);
        assertThat(large.message()).contains("超出");
    }

    private StructuredFilePreviewService.Preview preview(String format, byte[] bytes) {
        return previews.inspect(format, new ByteArrayInputStream(bytes), bytes.length);
    }

    private static String slide(String value) {
        return "<p:sld xmlns:p=\"%s\" xmlns:a=\"%s\"><a:p><a:r><a:t>%s</a:t></a:r></a:p></p:sld>"
                .formatted(P, A, value);
    }

    private static byte[] zip(Map<String, String> parts) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new ZipOutputStream(bytes)) {
            for (var part : parts.entrySet()) {
                output.putNextEntry(new ZipEntry(part.getKey()));
                output.write(part.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
