package com.john.campus.service;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.ResourceMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

/** 预览按当前资料版本和权限读取文件，不走下载计数。 */
@Service
public class ResourcePreviewService {

    private static final MediaType UTF8_TEXT = new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8);
    private static final int TEXT_PREVIEW_LIMIT = 256 * 1024;
    private static final Map<String, MediaType> PREVIEW_TYPES = Map.of(
            "pdf", MediaType.APPLICATION_PDF,
            "png", MediaType.IMAGE_PNG,
            "jpg", MediaType.IMAGE_JPEG,
            "jpeg", MediaType.IMAGE_JPEG,
            "txt", UTF8_TEXT,
            "md", UTF8_TEXT);

    private final ResourceMapper resourceMapper;
    private final FileInfoMapper fileInfoMapper;
    private final FileAvailabilityService fileAvailabilityService;
    private final FileStorageService fileStorageService;
    private final DownloadRateLimiter downloadRateLimiter;

    public ResourcePreviewService(ResourceMapper resourceMapper, FileInfoMapper fileInfoMapper,
                                  FileAvailabilityService fileAvailabilityService, FileStorageService fileStorageService,
                                  DownloadRateLimiter downloadRateLimiter) {
        this.resourceMapper = resourceMapper;
        this.fileInfoMapper = fileInfoMapper;
        this.fileAvailabilityService = fileAvailabilityService;
        this.fileStorageService = fileStorageService;
        this.downloadRateLimiter = downloadRateLimiter;
    }

    public PreviewFile loadPublic(Long resourceId, Long revision, String ip) {
        Resource resource = requireResource(resourceId, revision, UserContextHolder.getRequiredUserId(), ip);
        if (!resource.isVisibleToPublic()) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "资料不存在");
        }
        return loadFile(resource, revision);
    }

    public PreviewFile loadOwned(Long resourceId, Long revision, String ip) {
        Long userId = UserContextHolder.getRequiredUserId();
        Resource resource = requireResource(resourceId, revision, userId, ip);
        if (!Objects.equals(resource.getUploaderId(), userId)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "资料不存在");
        }
        if (Integer.valueOf(Resource.STATUS_DELETED).equals(resource.getStatus())) {
            throw new BusinessException(ErrorCode.RESOURCE_STATUS_INVALID, "资料已删除，无法预览");
        }
        return loadFile(resource, revision);
    }

    private Resource requireResource(Long resourceId, Long revision, long userId, String ip) {
        if (resourceId == null || resourceId <= 0 || revision == null || revision < 0) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "资料 ID 或版本不合法");
        }
        // 与原件下载共用传输限流，在访问数据库前拦截高频请求。
        downloadRateLimiter.checkDownloadLimit(userId, ip);
        Resource resource = resourceMapper.selectById(resourceId);
        if (resource == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "资料不存在");
        }
        return resource;
    }

    private PreviewFile loadFile(Resource resource, long revision) {
        if (resource.getRevision() != revision) {
            throw new BusinessException(ErrorCode.RESOURCE_STATUS_INVALID, "资料已变化，请刷新后重试");
        }
        FileInfo fileInfo = fileInfoMapper.selectNormalById(resource.getFileId());
        if (fileInfo == null) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "资料文件不存在");
        }
        String ext = fileInfo.getFileExt();
        MediaType type = ext == null ? null : PREVIEW_TYPES.get(ext.toLowerCase(Locale.ROOT));
        if (type == null) {
            throw new BusinessException(ErrorCode.FILE_TYPE_NOT_ALLOWED, "此文件格式暂不支持在线预览");
        }

        fileAvailabilityService.requireAvailable(fileInfo);
        FileStorageService.FileResource file = fileStorageService.loadAsResource(fileInfo);
        if (!UTF8_TEXT.equals(type)) {
            return new PreviewFile(file.inputStream(), file.contentLength(), type, false);
        }
        try (InputStream content = file.inputStream()) {
            byte[] prefix = content.readNBytes(TEXT_PREVIEW_LIMIT + 1);
            boolean truncated = prefix.length > TEXT_PREVIEW_LIMIT;
            int length = Math.min(prefix.length, TEXT_PREVIEW_LIMIT);
            if (truncated) {
                // 切点落在 UTF-8 字符内部时，退回到该字符起始位置。
                while (length > TEXT_PREVIEW_LIMIT - 3 && (prefix[length] & 0xc0) == 0x80) {
                    length--;
                }
            }
            return new PreviewFile(new ByteArrayInputStream(prefix, 0, length), length, type, truncated);
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "预览内容暂时无法读取");
        }
    }

    public record PreviewFile(InputStream inputStream, long contentLength, MediaType mediaType, boolean truncated) {
    }
}
