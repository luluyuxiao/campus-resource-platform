package com.john.campus.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface UploadSessionMapper {
    Integer verifySchema();

    Long lockActiveOwner(@Param("ownerId") long ownerId);

    Session findReusable(@Param("ownerId") long ownerId, @Param("name") String name,
                         @Param("size") long size, @Param("manifest") String manifest);

    int countOpen(@Param("ownerId") long ownerId);

    void insertSession(SessionInsert data);

    void insertParts(@Param("id") String id, @Param("hashes") List<String> hashes);

    Session get(@Param("id") String id, @Param("ownerId") long ownerId);

    Session lock(@Param("id") String id, @Param("ownerId") long ownerId);

    List<Part> parts(@Param("id") String id);

    Part part(@Param("id") String id, @Param("number") int number);

    int confirmPart(@Param("id") String id, @Param("ownerId") long ownerId, @Param("number") int number);

    void invalidatePart(@Param("id") String id, @Param("attempt") String attempt, @Param("number") int number);

    int setAttempt(@Param("id") String id, @Param("ownerId") long ownerId, @Param("attempt") String attempt);

    void insertAttempt(@Param("id") String id, @Param("attempt") String attempt, @Param("key") String key);

    int publish(@Param("id") String id, @Param("ownerId") long ownerId, @Param("attempt") String attempt,
                @Param("fileId") long fileId, @Param("secondUpload") boolean secondUpload);

    void release(@Param("id") String id, @Param("attempt") String attempt);

    int cancel(@Param("id") String id, @Param("ownerId") long ownerId);

    int expireBatch();

    List<Session> findStagingForCleanup();

    void markStagingCleaned(@Param("id") String id);

    List<UnusedAttempt> findAttemptsForCleanup();

    void markAttemptChecked(@Param("id") String id, @Param("retained") boolean retained);

    boolean isInactiveAttempt(@Param("id") String id);

    record SessionInsert(String id, long ownerId, String fileName, String fileExt, long fileSize, String fileMd5,
                         String manifestSha256, int partSize, int partCount) {
    }

    record Session(String id, long ownerId, String fileName, String fileExt, long fileSize, String fileMd5,
                   int partSize, int partCount, int state, Long fileId, boolean secondUpload,
                   LocalDateTime expiresAt, boolean active, boolean leaseActive) {
    }

    record Part(int partNumber, String partSha256, boolean ready) {
    }

    record UnusedAttempt(String id, String objectKey, String fileMd5, long fileSize) {
    }
}
