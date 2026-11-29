package com.john.campus.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface SearchIndexMapper {
    record Job(long resourceId, long revision, Long indexedRevision, int attempts) {}
    record Version(long resourceId, long revision) {}

    void enqueue(@Param("id") long id, @Param("revision") long revision);
    List<Version> scanResources(@Param("after") long after, @Param("limit") int limit);
    List<Job> due();
    Job find(long id);
    int claim(@Param("job") Job job, @Param("delay") int delay);
    String generation();
    int changeGeneration(@Param("expected") String expected, @Param("uuid") String uuid);
    void requeueAll();
    void complete(@Param("id") long id, @Param("revision") long revision, @Param("uuid") String uuid);
}
