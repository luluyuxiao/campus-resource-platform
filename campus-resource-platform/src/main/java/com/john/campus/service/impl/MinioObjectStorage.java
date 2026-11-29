package com.john.campus.service.impl;

import com.john.campus.common.ErrorCode;
import com.john.campus.entity.FileInfo;
import com.john.campus.exception.BusinessException;
import com.john.campus.service.FileStorageService.FileResource;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

/** 私有桶读写。对象标识由应用生成，客户端经既有权限入口访问文件。 */
@Component
public class MinioObjectStorage {

    private static final Logger log = LoggerFactory.getLogger(MinioObjectStorage.class);
    private static final Pattern OBJECT_KEY = Pattern.compile("[0-9a-f]{32}\\.[a-z0-9]{1,16}");
    private static final Pattern SESSION_ID = Pattern.compile("[0-9a-f]{32}");

    private final MinioClient client;
    private final String bucket;

    public MinioObjectStorage(@Value("${app.minio.enabled:false}") boolean enabled,
                              @Value("${app.minio.endpoint:}") String endpoint,
                              @Value("${app.minio.bucket:}") String bucket,
                              @Value("${app.minio.access-key:}") String accessKey,
                              @Value("${app.minio.secret-key:}") String secretKey) {
        this.bucket = bucket;
        if (!enabled) {
            this.client = null;
            return;
        }
        if (!StringUtils.hasText(endpoint) || !StringUtils.hasText(bucket)
                || !StringUtils.hasText(accessKey) || !StringUtils.hasText(secretKey)) {
            throw new IllegalArgumentException("启用 MinIO 时必须配置 endpoint、bucket 和访问凭据");
        }
        MinioClient configuredClient = MinioClient.builder().endpoint(endpoint).credentials(accessKey, secretKey).build();
        configuredClient.setTimeout(2_000, 15_000, 15_000);
        this.client = configuredClient;
    }

    boolean isEnabled() {
        return client != null;
    }

    @PreDestroy
    void close() throws Exception {
        if (isEnabled()) {
            client.close();
        }
    }

    void store(MultipartFile file, String key) {
        requireConfiguredKey(key);
        try (InputStream input = file.getInputStream()) {
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                    .stream(input, file.getSize(), null).contentType("application/octet-stream").build());
        } catch (Exception ex) {
            throw storageFailure("put", key, ex);
        }
    }

    void writePart(String sessionId, int part, byte[] content) {
        String key = stagingKey(sessionId, part);
        try (InputStream input = new ByteArrayInputStream(content)) {
            client.putObject(PutObjectArgs.builder().bucket(bucket).object(key)
                    .stream(input, (long) content.length, null).contentType("application/octet-stream").build());
        } catch (Exception ex) {
            throw storageFailure("put-part", key, ex);
        }
    }

    InputStream readPart(String sessionId, int part) throws FileNotFoundException {
        String key = stagingKey(sessionId, part);
        try {
            return client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (ErrorResponseException ex) {
            if ("NoSuchKey".equals(ex.errorResponse().code()) || "NoSuchObject".equals(ex.errorResponse().code())) {
                throw new FileNotFoundException("Upload part is missing");
            }
            throw storageFailure("get-part", key, ex);
        } catch (Exception ex) {
            throw storageFailure("get-part", key, ex);
        }
    }

    void removePart(String sessionId, int part) {
        remove(stagingKey(sessionId, part));
    }

    private String stagingKey(String sessionId, int part) {
        if (!isEnabled() || !SESSION_ID.matcher(sessionId).matches() || part < 0 || part >= 52) {
            throw new IllegalArgumentException("Invalid staging object");
        }
        return "upload-staging/" + sessionId + "/" + part;
    }

    void requireAvailable(FileInfo fileInfo) {
        String key = fileInfo.getStoragePath();
        requireConfiguredKey(key);
        long size;
        try {
            size = client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build()).size();
        } catch (Exception ex) {
            throw storageFailure("stat", key, ex);
        }
        if (fileInfo.getFileSize() == null || size != fileInfo.getFileSize()) {
            throw storageFailure("stat", key, new IllegalStateException("对象大小与记录不符"));
        }
    }

    FileResource load(FileInfo fileInfo) {
        String key = fileInfo.getStoragePath();
        requireConfiguredKey(key);
        GetObjectResponse response;
        try {
            response = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (Exception ex) {
            throw storageFailure("get", key, ex);
        }
        try {
            long size = Long.parseLong(response.headers().get("Content-Length"));
            if (fileInfo.getFileSize() == null || size < 0 || size != fileInfo.getFileSize()) {
                throw new IllegalStateException("对象大小与记录不符");
            }
            return new FileResource(response, size);
        } catch (RuntimeException ex) {
            try {
                response.close();
            } catch (IOException closeFailure) {
                ex.addSuppressed(closeFailure);
            }
            throw storageFailure("get", key, ex);
        }
    }

    void delete(String key) {
        requireConfiguredKey(key);
        remove(key);
    }

    private void remove(String key) {
        try {
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
        } catch (Exception ex) {
            throw storageFailure("delete", key, ex);
        }
    }

    private void requireConfiguredKey(String key) {
        if (!isEnabled() || key == null || !OBJECT_KEY.matcher(key).matches()) {
            throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "对象存储暂不可用");
        }
    }

    private BusinessException storageFailure(String operation, String key, Exception failure) {
        log.warn("对象存储操作失败: operation={}, object={}, error={}", operation, key,
                failure.getClass().getSimpleName());
        return new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "对象存储暂不可用");
    }
}
