package com.john.campus.service.impl;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.FileInfo;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.service.FileAvailabilityService;
import com.john.campus.service.FileAuthorizationService;
import com.john.campus.service.FileContentValidator;
import com.john.campus.service.FileMd5CacheService;
import com.john.campus.service.FileService;
import com.john.campus.service.FileStorageService;
import com.john.campus.vo.FileCheckVO;
import com.john.campus.vo.FileUploadVO;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

/**
 * 文件上传业务实现。文件 IO 在数据库事务之外，明确由其他文件赢得去重竞争时清理本次写入。
 */
@Service
public class FileServiceImpl implements FileService {

    private static final Logger log = LoggerFactory.getLogger(FileServiceImpl.class);

    /**
     * 业务侧文件大小上限，与 multipart 配置的 50MB 对齐，作为二次防御。
     */
    private static final long MAX_FILE_SIZE_BYTES = 50L * 1024 * 1024;
    /**
     * 原始文件名长度上限，对齐 file_info.original_name 的 VARCHAR(255)。
     */
    private static final int MAX_ORIGINAL_NAME_LENGTH = 255;
    /**
     * MD5 预检参数格式：32 位十六进制。
     */
    private static final String MD5_PATTERN = "^[a-fA-F0-9]{32}$";
    /**
     * 文件表访问入口。
     */
    private final FileInfoMapper fileInfoMapper;
    /**
     * 文件存储服务，负责 MD5 计算、落盘与删除补偿。
     */
    private final FileStorageService fileStorageService;
    /**
     * 文件元数据与当前用户授权的短事务服务。
     */
    private final FileAuthorizationService fileAuthorizationService;
    /**
     * 文件 MD5 三态缓存服务，统一处理负缓存、坏值清理和 Redis 降级。
     */
    private final FileMd5CacheService fileMd5CacheService;
    /**
     * 文件内容校验器在计算哈希和落盘前确认扩展名、MIME 与真实结构一致。
     */
    private final FileContentValidator fileContentValidator;
    /**
     * 秒传前确认既有物理文件健康，避免为缺失文件继续创建用户授权。
     */
    private final FileAvailabilityService fileAvailabilityService;
    private final TransactionTemplate transaction;

    public FileServiceImpl(
            FileInfoMapper fileInfoMapper,
            FileStorageService fileStorageService,
            FileMd5CacheService fileMd5CacheService,
            FileAuthorizationService fileAuthorizationService,
            FileContentValidator fileContentValidator,
            FileAvailabilityService fileAvailabilityService,
            TransactionTemplate transaction) {
        this.fileInfoMapper = fileInfoMapper;
        this.fileStorageService = fileStorageService;
        this.fileMd5CacheService = fileMd5CacheService;
        this.fileAuthorizationService = fileAuthorizationService;
        this.fileContentValidator = fileContentValidator;
        this.fileAvailabilityService = fileAvailabilityService;
        this.transaction = transaction;
    }

    /**
     * 上传主流程：校验和文件 IO 在事务外完成，命中去重则秒传，否则落盘后入库。
     */
    @Override
    public FileUploadVO upload(MultipartFile file) {
        String fileExt = validateAndResolveExt(file, MAX_FILE_SIZE_BYTES);
        FileContentValidator.ValidatedFileType validatedType = fileContentValidator.validate(file, fileExt);
        String fileMd5 = fileStorageService.calculateMd5(file);
        long fileSize = file.getSize();

        // MD5 和大小用于定位候选。跨用户复用对象前核对实际内容。
        FileInfo existing = fileInfoMapper.selectByMd5AndSize(fileMd5, fileSize);
        if (existing != null) {
            return secondUpload(file, existing);
        }

        // 未命中：先写物理文件，再提交元数据与引用授权。
        Long uploaderId = UserContextHolder.getRequiredUserId();
        FileStorageService.StoredFile stored = fileStorageService.store(file, fileExt);
        FileInfo fileInfo = buildFileInfo(file, fileMd5, fileSize, fileExt, validatedType.mimeType(), stored, uploaderId);
        return persistOrFallback(file, fileInfo, stored, fileMd5, fileSize);
    }

    /** 会话已记录候选对象 Key。事务内发布授权和完成结果，失败的物理对象由会话任务对账。 */
    FileUploadVO completeChunked(MultipartFile file, String expectedMd5, String candidateKey,
                                 MinioObjectStorage storage, Consumer<FileUploadVO> publish) {
        String fileExt = validateAndResolveExt(file, UploadSessionService.MAX_FILE_BYTES);
        if (!candidateKey.endsWith("." + fileExt)) throw new IllegalArgumentException("Upload key extension mismatch");
        String md5 = fileStorageService.calculateMd5(file);
        if (!expectedMd5.equals(md5)) throw new BusinessException(ErrorCode.PARAM_ERROR, "合并文件的摘要校验失败");
        FileContentValidator.ValidatedFileType validated = fileContentValidator.validate(file, fileExt);
        long ownerId = UserContextHolder.getRequiredUserId();
        long size = file.getSize();
        FileInfo existing = fileInfoMapper.selectByMd5AndSize(md5, size);
        if (existing != null) return reuseChunked(file, existing, ownerId, publish);

        storage.store(file, candidateKey);
        var stored = new FileStorageService.StoredFile(candidateKey, candidateKey, FileInfo.STORAGE_TYPE_MINIO);
        FileInfo created = buildFileInfo(file, md5, size, fileExt, validated.mimeType(), stored, ownerId);
        FileUploadVO result;
        try {
            result = transaction.execute(status -> {
                fileAuthorizationService.createAuthorizedFile(created, ownerId);
                FileUploadVO uploaded = toUploadVO(created, false);
                publish.accept(uploaded);
                return uploaded;
            });
        } catch (DuplicateKeyException ex) {
            FileInfo winner = fileInfoMapper.selectByMd5AndSize(md5, size);
            if (winner == null) throw ex;
            return reuseChunked(file, winner, ownerId, publish);
        }
        fileMd5CacheService.putFound(md5, size, created.getId());
        return result;
    }

    private FileUploadVO reuseChunked(MultipartFile upload, FileInfo existing, long ownerId, Consumer<FileUploadVO> publish) {
        verifyReusable(upload, existing);
        var result = toUploadVO(existing, true, resolveOriginalName(upload, "uploaded-file"));
        transaction.executeWithoutResult(status -> {
            fileAuthorizationService.authorizeExistingFile(existing.getId(), ownerId);
            publish.accept(result);
        });
        fileMd5CacheService.putFound(existing.getFileMd5(), existing.getFileSize(), existing.getId());
        return result;
    }

    FileUploadVO getCompletedChunked(long fileId, long ownerId, boolean secondUpload, String fileName) {
        FileInfo fileInfo = fileInfoMapper.selectAuthorizedNormalById(fileId, ownerId);
        if (fileInfo == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "上传结果不可用");
        fileAvailabilityService.requireAvailable(fileInfo);
        return toUploadVO(fileInfo, secondUpload, fileName);
    }

    /**
     * MD5 预检，供前端上传前判断是否可秒传；三态缓存只跳过可证明不必要的查库。
     */
    @Override
    public FileCheckVO checkByMd5AndSize(String fileMd5, Long fileSize) {
        if (!StringUtils.hasText(fileMd5) || !fileMd5.matches(MD5_PATTERN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "fileMd5 格式不正确");
        }
        if (fileSize == null || fileSize < 0) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "fileSize 不合法");
        }
        FileMd5CacheService.LookupResult cacheResult = fileMd5CacheService.get(fileMd5, fileSize);
        if (cacheResult.state() == FileMd5CacheService.CacheState.FOUND) {
            // 全局文件命中不等于当前用户有引用权限，仍需查询授权表且不能泄露未授权 fileId。
            return authorizedCheckResult(cacheResult.fileId());
        }
        if (cacheResult.state() == FileMd5CacheService.CacheState.NOT_FOUND) {
            // 负缓存只表达 file_info 未命中，不需要再查询文件表或授权表。
            return new FileCheckVO(false, null);
        }

        FileInfo fileInfo = fileInfoMapper.selectByMd5AndSize(fileMd5, fileSize);
        if (fileInfo == null) {
            fileMd5CacheService.putNotFound(fileMd5, fileSize);
            return new FileCheckVO(false, null);
        }
        fileMd5CacheService.putFound(fileMd5, fileSize, fileInfo.getId());
        return authorizedCheckResult(fileInfo.getId());
    }

    /**
     * 插入新文件并发布缓存。提交结果不明时保留物理文件供事后核对。
     */
    private FileUploadVO persistOrFallback(
            MultipartFile uploaded, FileInfo fileInfo, FileStorageService.StoredFile stored, String fileMd5, Long fileSize) {
        try {
            fileAuthorizationService.createAuthorizedFile(fileInfo, fileInfo.getUploaderId());
        } catch (DuplicateKeyException ex) {
            FileInfo concurrent = fileInfoMapper.selectByMd5AndSize(fileMd5, fileSize);
            if (concurrent == null) {
                log.warn("缺少唯一键冲突记录，保留文件供核对: storageType={}, file={}",
                        stored.storageType(), stored.storedName());
                throw new BusinessException(ErrorCode.DATA_DUPLICATE, "文件已存在");
            }
            if (!Objects.equals(concurrent.getStorageType(), stored.storageType())
                    || !Objects.equals(concurrent.getStoragePath(), stored.storagePath())) {
                cleanupUnusedUpload(stored);
            }
            return secondUpload(uploaded, concurrent);
        } catch (RuntimeException ex) {
            log.warn("文件登记未获确认，保留文件供核对: storageType={}, file={}",
                    stored.storageType(), stored.storedName());
            throw ex;
        }
        fileMd5CacheService.putFound(fileMd5, fileSize, fileInfo.getId());
        return toUploadVO(fileInfo, false);
    }

    private void cleanupUnusedUpload(FileStorageService.StoredFile stored) {
        try {
            fileStorageService.delete(stored);
        } catch (RuntimeException ex) {
            log.warn("清理去重竞争文件失败: storageType={}, file={}", stored.storageType(), stored.storedName());
        }
    }

    /**
     * 已验证内容一致时授予引用权，并在授权提交后回填缓存。
     */
    private FileUploadVO secondUpload(MultipartFile uploaded, FileInfo fileInfo) {
        verifyReusable(uploaded, fileInfo);
        fileAuthorizationService.authorizeExistingFile(
                fileInfo.getId(), UserContextHolder.getRequiredUserId());
        // 授权事务成功后才写缓存；Redis 失败不影响已经提交的数据库正确性。
        fileMd5CacheService.putFound(fileInfo.getFileMd5(), fileInfo.getFileSize(), fileInfo.getId());
        return toUploadVO(fileInfo, true, resolveOriginalName(uploaded, "uploaded-file"));
    }

    private void verifyReusable(MultipartFile uploaded, FileInfo fileInfo) {
        if (!fileInfo.isNormal()) {
            throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "文件暂不可用");
        }
        fileAvailabilityService.requireAvailable(fileInfo);
        requireSameContent(uploaded, fileInfo);
    }

    private void requireSameContent(MultipartFile uploaded, FileInfo candidate) {
        FileStorageService.FileResource actual = fileStorageService.loadAsResource(candidate);
        try (InputStream stored = actual.inputStream(); InputStream incoming = uploaded.getInputStream()) {
            long remaining = uploaded.getSize();
            if (actual.contentLength() != remaining) throw new IOException("Unexpected stored length");
            byte[] left = new byte[64 * 1024];
            byte[] right = new byte[left.length];
            boolean equal = true;
            while (remaining > 0) {
                int size = (int) Math.min(remaining, left.length);
                if (stored.readNBytes(left, 0, size) != size || incoming.readNBytes(right, 0, size) != size) {
                    throw new IOException("Incomplete file content");
                }
                equal &= Arrays.equals(left, 0, size, right, 0, size);
                remaining -= size;
            }
            if (stored.read() != -1 || incoming.read() != -1) throw new IOException("Unexpected trailing content");
            if (!equal) throw new BusinessException(ErrorCode.DATA_DUPLICATE, "文件摘要冲突，无法复用已有文件");
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "暂时无法校验文件内容");
        }
    }

    /**
     * 全局 MD5 缓存只用于定位候选文件，最终是否返回 fileId 必须按当前用户查库授权。
     */
    private FileCheckVO authorizedCheckResult(Long fileId) {
        Long userId = UserContextHolder.getRequiredUserId();
        FileInfo authorized = fileInfoMapper.selectAuthorizedNormalById(fileId, userId);
        if (authorized == null) {
            return new FileCheckVO(false, null);
        }
        fileAvailabilityService.requireAvailable(authorized);
        return new FileCheckVO(true, fileId);
    }

    /**
     * 上传前校验（非空、大小、扩展名白名单），并返回安全扩展名。
     */
    private String validateAndResolveExt(MultipartFile file, long limit) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "上传文件不能为空");
        }
        if (file.getSize() > limit) {
            throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        }
        String fileExt = fileStorageService.resolveExtension(file.getOriginalFilename());
        if (!StringUtils.hasText(fileExt)) {
            throw new BusinessException(ErrorCode.FILE_TYPE_NOT_ALLOWED);
        }
        return fileExt;
    }

    /**
     * 组装待入库的文件实体，上传者取自当前登录上下文而非前端传参。
     */
    private FileInfo buildFileInfo(
            MultipartFile file,
            String fileMd5,
            Long fileSize,
            String fileExt,
            String serverMimeType,
            FileStorageService.StoredFile stored,
            Long uploaderId) {
        FileInfo fileInfo = new FileInfo();
        fileInfo.setFileMd5(fileMd5);
        fileInfo.setOriginalName(resolveOriginalName(file, stored.storedName()));
        fileInfo.setStoredName(stored.storedName());
        fileInfo.setFileExt(fileExt);
        // 只保存服务端白名单映射出的 MIME，不能把客户端可伪造的 Content-Type 持久化。
        fileInfo.setMimeType(serverMimeType);
        fileInfo.setFileSize(fileSize);
        fileInfo.setStorageType(stored.storageType());
        fileInfo.setStoragePath(stored.storagePath());
        fileInfo.setUploaderId(uploaderId);
        fileInfo.setRefCount(1);
        fileInfo.setStatus(FileInfo.STATUS_NORMAL);
        return fileInfo;
    }

    /**
     * 取原始文件名末段并限长；缺失时回退存储名，保证列非空且不含路径。
     */
    private String resolveOriginalName(MultipartFile file, String storedName) {
        String original = file.getOriginalFilename();
        if (!StringUtils.hasText(original)) {
            return storedName;
        }
        String pureName = Paths.get(original).getFileName().toString();
        return pureName.length() > MAX_ORIGINAL_NAME_LENGTH
                ? pureName.substring(0, MAX_ORIGINAL_NAME_LENGTH)
                : pureName;
    }

    /**
     * 将文件实体与秒传标志组装为上传响应 VO，不直接对外暴露 Entity。
     */
    private FileUploadVO toUploadVO(FileInfo fileInfo, boolean secondUpload) {
        return toUploadVO(fileInfo, secondUpload, fileInfo.getOriginalName());
    }

    private FileUploadVO toUploadVO(FileInfo fileInfo, boolean secondUpload, String fileName) {
        return new FileUploadVO(
                fileInfo.getId(),
                fileInfo.getFileMd5(),
                fileName,
                fileInfo.getFileSize(),
                fileInfo.getFileExt(),
                secondUpload);
    }

}
