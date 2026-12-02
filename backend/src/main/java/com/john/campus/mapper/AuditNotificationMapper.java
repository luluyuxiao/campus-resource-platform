package com.john.campus.mapper;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface AuditNotificationMapper {
    record Message(long id, long resourceId, long resourceRevision, String resourceTitle, int actionType,
                   String auditReason, LocalDateTime createdAt, LocalDateTime readAt) {}

    record Pending(long id, int attempts) {}

    record DeadLetter(long id, int attempts, String lastError, LocalDateTime createdAt) {}

    int capture(long id);

    List<Pending> due(int limit);

    int claim(@Param("pending") Pending pending, @Param("token") String token);

    void defer(@Param("id") long id, @Param("token") String token, @Param("delaySeconds") int delaySeconds,
               @Param("error") String error);

    int markDead(Pending pending);

    int deliver(long id);

    boolean exists(long id);

    List<Message> inbox(@Param("recipientId") long recipientId, @Param("beforeId") Long beforeId,
                        @Param("limit") int limit);

    int markRead(@Param("id") long id, @Param("recipientId") long recipientId);

    List<DeadLetter> deadLetters(@Param("beforeId") Long beforeId, @Param("limit") int limit);

    int replay(@Param("id") long id, @Param("actor") long actor);
}
