package com.john.campus.search;

import com.john.campus.entity.FileInfo;
import com.john.campus.service.FileAvailabilityService;
import com.john.campus.service.FileStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.StreamingHttpOutputMessage;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
@ConditionalOnProperty(name = "app.full-text.enabled", havingValue = "true")
public class DocumentTextExtractor {
    private static final long MAX_FILE_BYTES = 25 * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = 240_000;
    private static final Map<String, String> TYPES = Map.of(
            "txt", "text/plain",
            "pdf", "application/pdf",
            "doc", "application/msword",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "ppt", "application/vnd.ms-powerpoint",
            "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
    private final RestClient tika;
    private final FileStorageService files;
    private final FileAvailabilityService availability;

    public DocumentTextExtractor(@Value("${app.full-text.tika-url}") String url, FileStorageService files,
                                 FileAvailabilityService availability) {
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(2000);
        requests.setReadTimeout(22000);
        this.tika = RestClient.builder().baseUrl(url).requestFactory(requests).build();
        this.files = files;
        this.availability = availability;
    }

    String extract(FileInfo file) {
        String type = file.getFileExt() == null ? null : TYPES.get(file.getFileExt().toLowerCase(Locale.ROOT));
        Long size = file.getFileSize();
        if (type == null || size == null || size <= 0 || size > MAX_FILE_BYTES) return "";
        availability.requireAvailable(file);
        FileStorageService.FileResource source = files.loadAsResource(file);
        try (InputStream input = source.inputStream()) {
            if (source.contentLength() != file.getFileSize()) throw new IOException("文件长度与登记不符");
            return tika.put().uri("/tika")
                    .contentType(MediaType.parseMediaType(type)).contentLength(source.contentLength())
                    .accept(MediaType.TEXT_PLAIN)
                    .header("X-Tika-Skip-Embedded", "true")
                    .body((StreamingHttpOutputMessage.Body) output -> input.transferTo(output))
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        // 无法解析的格式和密码保护文件仍可通过资料元数据搜索。
                        if (status == 415 || status == 422) return "";
                        if (status != 200) throw new IOException("Tika 提取失败: HTTP " + status);
                        return new String(response.getBody().readNBytes(MAX_TEXT_BYTES), StandardCharsets.UTF_8)
                                .replace('\u0000', ' ').strip();
                    });
        } catch (IOException ex) {
            throw new IllegalStateException("无法读取待索引文件", ex);
        }
    }
}
