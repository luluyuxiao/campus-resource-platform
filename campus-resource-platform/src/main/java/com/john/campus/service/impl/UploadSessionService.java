package com.john.campus.service.impl;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.FileInfo;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.UploadSessionMapper;
import com.john.campus.mapper.UploadSessionMapper.Part;
import com.john.campus.mapper.UploadSessionMapper.Session;
import com.john.campus.mapper.UploadSessionMapper.SessionInsert;
import com.john.campus.service.FileContentValidator;
import com.john.campus.service.FileStorageService;
import com.john.campus.vo.FileUploadVO;
import jakarta.annotation.PostConstruct;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/** MySQL 保存会话和完成令牌，私有 MinIO 保存多个实例可读取的分片。 */
@Service
public class UploadSessionService {
    private static final Logger log = LoggerFactory.getLogger(UploadSessionService.class);
    private static final int OPEN = 0;
    private static final int COMPLETING = 1;
    private static final int COMPLETED = 2;
    private static final int CANCELLED = 3;
    private static final int EXPIRED = 4;
    private static final int PART_BYTES = 5 * 1024 * 1024;
    static final long MAX_FILE_BYTES = 256L * 1024 * 1024;
    private static final int MAX_OPEN_PER_OWNER = 3;
    private static final Pattern SESSION_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern MD5 = Pattern.compile("[0-9a-fA-F]{32}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern ASSEMBLY_NAME = Pattern.compile("[0-9a-f]{32}-[0-9]+\\.part");
    private static final HexFormat HEX = HexFormat.of();

    private final UploadSessionMapper sessions;
    private final FileInfoMapper files;
    private final FileServiceImpl uploads;
    private final FileStorageService storage;
    private final FileContentValidator validator;
    private final MinioObjectStorage minio;
    private final TransactionTemplate transaction;
    private final boolean enabled;
    private final long minFreeSpace;
    private final Path assemblyDirectory;
    private final Semaphore partSlots = new Semaphore(8);
    private final Semaphore mergeSlots = new Semaphore(2);

    public UploadSessionService(UploadSessionMapper sessions, FileInfoMapper files, FileServiceImpl uploads,
                                FileStorageService storage, FileContentValidator validator, MinioObjectStorage minio,
                                TransactionTemplate transaction, @Value("${app.upload.chunks.enabled:false}") boolean enabled,
                                @Value("${app.minio.write-enabled:false}") boolean minioWrites,
                                @Value("${app.upload.min-free-space-bytes}") long minFreeSpace,
                                @Value("${app.upload.storage-path}") String uploadPath) {
        if (enabled && (!minioWrites || !minio.isEnabled())) {
            throw new IllegalArgumentException("分片上传需要启用 MinIO 对象存储写入");
        }
        this.sessions = sessions;
        this.files = files;
        this.uploads = uploads;
        this.storage = storage;
        this.validator = validator;
        this.minio = minio;
        this.transaction = transaction;
        this.enabled = enabled;
        this.minFreeSpace = minFreeSpace;
        this.assemblyDirectory = Path.of(uploadPath).toAbsolutePath().normalize().resolve(".chunk-assembly");
    }

    @PostConstruct
    void checkSchema() {
        if (!enabled) return;
        try {
            sessions.verifySchema();
        } catch (RuntimeException ex) {
            throw new IllegalStateException("启用分片上传前请执行 file_upload_session 数据库迁移", ex);
        }
    }

    public UploadConfig config() {
        return new UploadConfig(enabled, PART_BYTES, MAX_FILE_BYTES);
    }

    @Transactional
    public UploadView start(StartRequest request) {
        requireEnabled();
        checkRequest(request);
        String extension = storage.resolveExtension(request.fileName());
        if (!validator.supportsExtension(extension)) throw new BusinessException(ErrorCode.FILE_TYPE_NOT_ALLOWED);
        long owner = UserContextHolder.getRequiredUserId();
        if (sessions.lockActiveOwner(owner) == null) throw new BusinessException(ErrorCode.FORBIDDEN);
        List<String> hashes = request.partSha256().stream().map(hash -> hash.toLowerCase(Locale.ROOT)).toList();
        MessageDigest digest = sha256();
        for (String hash : hashes) digest.update(HEX.parseHex(hash));
        String manifest = HEX.formatHex(digest.digest());
        String md5 = request.fileMd5().toLowerCase(Locale.ROOT);
        Session existing = sessions.findReusable(owner, request.fileName(), request.fileSize(), manifest);
        if (existing != null) {
            if (!existing.fileMd5().equals(md5)) throw invalid("全文件摘要与已有分片会话不一致");
            return view(existing);
        }
        if (sessions.countOpen(owner) >= MAX_OPEN_PER_OWNER) {
            throw new BusinessException(ErrorCode.RATE_LIMITED, "待完成上传过多，请先取消或完成已有上传");
        }
        String id = newId();
        sessions.insertSession(new SessionInsert(id, owner, request.fileName(), extension, request.fileSize(), md5,
                manifest, PART_BYTES, hashes.size()));
        sessions.insertParts(id, hashes);
        return view(requireOwned(sessions.get(id, owner)));
    }

    public UploadView status(String id) {
        return view(loadOwned(id));
    }

    public void putPart(String id, int number, String suppliedHash, long size, InputStream body) {
        Session session = loadOwned(id);
        requireOpen(session);
        if (number < 0 || number >= session.partCount()) throw invalid("分片编号无效");
        Part part = sessions.part(id, number);
        if (part == null) throw changed();
        if (suppliedHash == null || !part.partSha256().equalsIgnoreCase(suppliedHash)) throw invalid("分片摘要与会话不一致");
        int expected = partLength(session, number);
        if (size >= 0 && expected != size) throw invalid("分片大小与会话不一致");
        if (!partSlots.tryAcquire()) throw busy("上传繁忙，请稍后重试分片");
        try {
            byte[] content = body.readNBytes(expected + 1);
            if (content.length != expected || !part.partSha256().equals(HEX.formatHex(sha256().digest(content)))) {
                throw invalid("分片内容校验失败");
            }
            if (part.ready()) return;
            // 同一编号须通过同一份 SHA-256 校验才允许写入固定暂存 Key。
            minio.writePart(id, number, content);
            if (sessions.confirmPart(id, session.ownerId(), number) != 1) throw changed();
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "读取分片失败，可重试");
        } finally {
            partSlots.release();
        }
    }

    public FileUploadVO complete(String id) {
        Session session = loadOwned(id);
        if (session.state() == COMPLETED) return completed(session);
        if (!mergeSlots.tryAcquire()) throw busy("合并繁忙，请稍后重试");
        try {
            Claim claim = transaction.execute(status -> claim(session.id(), session.ownerId()));
            if (claim.session().state() == COMPLETED) return completed(claim.session());
            try {
                return combine(claim);
            } catch (RuntimeException ex) {
                try {
                    sessions.release(id, claim.attempt());
                } catch (RuntimeException releaseFailure) {
                    ex.addSuppressed(releaseFailure);
                }
                throw ex;
            }
        } finally {
            mergeSlots.release();
        }
    }

    @Transactional
    public void cancel(String id) {
        requireEnabled();
        long owner = UserContextHolder.getRequiredUserId();
        validateId(id);
        Session session = requireOwned(sessions.lock(id, owner));
        if (session.state() == CANCELLED) return;
        requireOpen(session);
        if (sessions.cancel(id, owner) != 1) throw changed();
    }

    private Claim claim(String id, long owner) {
        Session session = requireOwned(sessions.lock(id, owner));
        if (session.state() == COMPLETED) return new Claim(session, null, null, List.of());
        if (!session.active() || session.state() >= CANCELLED) throw changed();
        if (session.state() == COMPLETING && session.leaseActive()) throw changed();
        List<Part> parts = sessions.parts(id);
        if (parts.size() != session.partCount() || parts.stream().anyMatch(part -> !part.ready())) {
            throw new BusinessException(ErrorCode.RESOURCE_STATUS_INVALID, "仍有分片未完成");
        }
        String attempt = newId();
        String key = attempt + "." + session.fileExt();
        if (sessions.setAttempt(id, owner, attempt) != 1) throw changed();
        sessions.insertAttempt(id, attempt, key);
        return new Claim(session, attempt, key, parts);
    }

    private FileUploadVO combine(Claim claim) {
        Path temporary = null;
        try {
            Session session = claim.session();
            Files.createDirectories(assemblyDirectory);
            if (Files.isSymbolicLink(assemblyDirectory)) throw new IOException("Invalid assembly directory");
            temporary = Files.createTempFile(assemblyDirectory, claim.attempt() + "-", ".part");
            if (Files.getFileStore(temporary).getUsableSpace() - minFreeSpace < session.fileSize()) {
                throw new BusinessException(ErrorCode.STORAGE_INSUFFICIENT);
            }
            try (OutputStream output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[64 * 1024];
                for (Part part : claim.parts()) {
                    try {
                        copyVerifiedPart(session, part, buffer, output);
                    } catch (FileNotFoundException | InvalidPartException ex) {
                        sessions.invalidatePart(session.id(), claim.attempt(), part.partNumber());
                        throw ex;
                    }
                }
            }
            var assembled = new AssembledFile(temporary, session.fileName(), session.fileSize());
            return uploads.completeChunked(assembled, session.fileMd5(), claim.objectKey(), minio, result -> {
                if (sessions.publish(session.id(), session.ownerId(), claim.attempt(), result.fileId(), result.secondUpload()) != 1) {
                    throw changed();
                }
            });
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "合并分片失败，可重试");
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ex) {
                    log.warn("Could not remove a local upload assembly", ex);
                }
            }
        }
    }

    private void copyVerifiedPart(Session session, Part part, byte[] buffer, OutputStream output) throws IOException {
        MessageDigest digest = sha256();
        int remaining = partLength(session, part.partNumber());
        try (InputStream input = minio.readPart(session.id(), part.partNumber())) {
            while (remaining > 0) {
                int count = input.readNBytes(buffer, 0, Math.min(remaining, buffer.length));
                if (count == 0) throw new InvalidPartException();
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
                remaining -= count;
            }
            if (input.read() != -1 || !part.partSha256().equals(HEX.formatHex(digest.digest()))) {
                throw new InvalidPartException();
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.upload.chunks.cleanup-delay-ms:60000}")
    public void cleanExpired() {
        if (!enabled) return;
        sessions.expireBatch();
        for (Session session : sessions.findStagingForCleanup()) {
            try {
                for (int number = 0; number < session.partCount(); number++) minio.removePart(session.id(), number);
                sessions.markStagingCleaned(session.id());
            } catch (RuntimeException ex) {
                log.warn("Upload staging cleanup will retry for session {}", session.id());
            }
        }
        for (var attempt : sessions.findAttemptsForCleanup()) {
            try {
                // 候选未发布或回退后才进入此窗口。已登记的对象（含历史状态）禁止删除。
                FileInfo registered = files.selectByMd5AndSize(attempt.fileMd5(), attempt.fileSize());
                boolean retained = registered != null && Integer.valueOf(FileInfo.STORAGE_TYPE_MINIO).equals(registered.getStorageType())
                        && attempt.objectKey().equals(registered.getStoragePath());
                if (!retained) minio.delete(attempt.objectKey());
                sessions.markAttemptChecked(attempt.id(), retained);
            } catch (RuntimeException ex) {
                log.warn("Upload candidate reconciliation will retry for attempt {}", attempt.id());
            }
        }
        cleanLocalAssemblies();
    }

    private void cleanLocalAssemblies() {
        if (!Files.isDirectory(assemblyDirectory, LinkOption.NOFOLLOW_LINKS)) return;
        Instant oldestActive = Instant.now().minus(Duration.ofHours(1));
        try (var entries = Files.newDirectoryStream(assemblyDirectory)) {
            int checked = 0;
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (!ASSEMBLY_NAME.matcher(name).matches() || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                        || !Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(oldestActive)) continue;
                if (sessions.isInactiveAttempt(name.substring(0, 32))) Files.deleteIfExists(entry);
                if (++checked >= 32) break;
            }
        } catch (IOException | java.nio.file.DirectoryIteratorException ex) {
            log.warn("Local assembly cleanup will retry", ex);
        }
    }

    private FileUploadVO completed(Session session) {
        return uploads.getCompletedChunked(session.fileId(), session.ownerId(), session.secondUpload(), session.fileName());
    }

    private UploadView view(Session session) {
        List<Integer> ready = sessions.parts(session.id()).stream().filter(Part::ready).map(Part::partNumber).toList();
        int state = !session.active() && session.state() <= COMPLETING && !session.leaseActive() ? EXPIRED : session.state();
        return new UploadView(session.id(), state, session.partSize(), session.partCount(), ready, session.fileId(), session.expiresAt());
    }

    private Session loadOwned(String id) {
        requireEnabled();
        validateId(id);
        return requireOwned(sessions.get(id, UserContextHolder.getRequiredUserId()));
    }

    private static Session requireOwned(Session session) {
        if (session == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "上传会话不存在");
        return session;
    }

    private static void requireOpen(Session session) {
        if (!session.active() || session.state() != OPEN) throw changed();
    }

    private void requireEnabled() {
        if (!enabled) throw new BusinessException(ErrorCode.FILE_TEMPORARILY_UNAVAILABLE, "分片上传尚未启用");
    }

    private static int partLength(Session session, int number) {
        return (int) Math.min(session.partSize(), session.fileSize() - (long) number * session.partSize());
    }

    private static void validateId(String id) {
        if (id == null || !SESSION_ID.matcher(id).matches()) throw invalid("上传会话 ID 不合法");
    }

    private static void checkRequest(StartRequest request) {
        if (request == null || request.fileName() == null || request.fileName().isBlank() || request.fileName().length() > 255
                || request.fileName().indexOf('/') >= 0 || request.fileName().indexOf('\\') >= 0
                || request.fileName().codePoints().anyMatch(Character::isISOControl)
                || request.fileSize() == null || request.fileSize() <= 0
                || request.fileMd5() == null || !MD5.matcher(request.fileMd5()).matches()) throw invalid("上传文件信息不合法");
        if (request.fileSize() > MAX_FILE_BYTES) throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        long count = (request.fileSize() + PART_BYTES - 1) / PART_BYTES;
        if (request.partSha256() == null || request.partSha256().size() != count
                || request.partSha256().stream().anyMatch(hash -> hash == null || !SHA256.matcher(hash).matches())) {
            throw invalid("分片清单不合法");
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.PARAM_ERROR, message);
    }

    private static BusinessException busy(String message) {
        return new BusinessException(ErrorCode.RATE_LIMITED, message);
    }

    private static BusinessException changed() {
        return new BusinessException(ErrorCode.RESOURCE_STATUS_INVALID, "上传会话状态已变化，请刷新进度");
    }

    public record StartRequest(String fileName, Long fileSize, String fileMd5, List<String> partSha256) {}

    public record UploadConfig(boolean enabled, int partSize, long maxFileSize) {}

    public record UploadView(String sessionId, int state, int partSize, int partCount, List<Integer> uploadedParts,
                             Long fileId, LocalDateTime expiresAt) {}

    private record Claim(Session session, String attempt, String objectKey, List<Part> parts) {}

    private static class InvalidPartException extends IOException {}

    private record AssembledFile(Path path, String name, long size) implements MultipartFile {
        @Override public String getName() { return "file"; }
        @Override public String getOriginalFilename() { return name; }
        @Override public String getContentType() { return "application/octet-stream"; }
        @Override public boolean isEmpty() { return size == 0; }
        @Override public long getSize() { return size; }
        @Override public byte[] getBytes() throws IOException { return Files.readAllBytes(path); }
        @Override public InputStream getInputStream() throws IOException { return Files.newInputStream(path); }
        @Override public void transferTo(File dest) throws IOException { Files.copy(path, dest.toPath()); }
    }
}
