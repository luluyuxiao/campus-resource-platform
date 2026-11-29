package com.john.campus.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface SearchIndexMapper {
    record Job(long resourceId, long revision, Long indexedRevision, int attempts, String attemptToken) {}
    record Version(long resourceId, long revision) {}
    record Backlog(long pending, long ready, long withFailures) {}
    record Probe(LocalDateTime probeAt, String probeFailureCode) {}
    record OperationJob(long resourceId, long revision, Long currentRevision, Long indexedRevision, int attempts,
                        String state, String retryToken, LocalDateTime attemptedAt, LocalDateTime nextAttemptAt,
                        String failureCode, LocalDateTime failedAt, Long lastRetriedBy, LocalDateTime lastRetriedAt) {}

    void enqueue(@Param("id") long id, @Param("revision") long revision);
    List<Version> scanResources(@Param("after") long after, @Param("limit") int limit);
    List<Job> due();
    Job find(long id);
    int claim(@Param("job") Job job, @Param("delay") int delay, @Param("token") String token);
    String generation();
    int changeGeneration(@Param("expected") String expected, @Param("uuid") String uuid);
    void requeueAll();
    void complete(@Param("id") long id, @Param("revision") long revision, @Param("uuid") String uuid,
                  @Param("token") String token);
    void recordFailure(@Param("id") long id, @Param("revision") long revision, @Param("uuid") String uuid,
                       @Param("token") String token, @Param("code") String code);
    void recordProbe(@Param("code") String code);
    Probe probe();
    Backlog backlog();
    List<OperationJob> operationJobs(@Param("resourceId") Long resourceId, @Param("limit") int limit);
    int expedite(@Param("id") long id, @Param("revision") long revision, @Param("token") String token,
                 @Param("actor") long actor);
}
