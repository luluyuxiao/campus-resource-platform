package com.john.campus.mapper;

import com.john.campus.entity.LimitedClaimActivity;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ClaimMapper {
    enum Status { PENDING, CLAIMED }
    record Order(String requestId, long activityId, long userId, long requestedAt, Status status) {}
    record Job(String requestId, int attempts, LocalDateTime nextAttemptAt, String lastFailure) {}

    int insertActivity(LimitedClaimActivity activity);
    LimitedClaimActivity findActivity(@Param("id") long id);
    LimitedClaimActivity lockActivity(@Param("id") long id);
    List<LimitedClaimActivity> listActivities(@Param("beforeId") Long beforeId);
    List<LimitedClaimActivity> findGates(@Param("afterId") long afterId, @Param("readyBefore") long readyBefore);
    int setEpoch(@Param("id") long id, @Param("epoch") String epoch);
    int markDrained(@Param("id") long id, @Param("epoch") String epoch);
    boolean isEnabledUser(@Param("userId") long userId);
    Order findOrder(@Param("activityId") long activityId, @Param("userId") long userId);
    Order findRequest(@Param("id") String requestId);
    Order lockRequest(@Param("id") String requestId);
    List<Order> ordersForActivity(@Param("activityId") long activityId);
    List<Order> ordersForUser(@Param("userId") long userId, @Param("activities") List<Long> activities);
    int reserve(@Param("id") long activityId, @Param("epoch") String epoch);
    int insertOrder(Order order);
    int incrementClaimed(@Param("id") long activityId);
    int complete(@Param("id") String requestId);
    List<Job> due();
    int defer(@Param("job") Job job, @Param("delay") int delaySeconds);
    int recordPublishResult(@Param("job") Job job, @Param("failure") String failure);
    int recordConsumerFailure(@Param("id") String requestId);
    List<Job> pendingJobs(@Param("activityId") long activityId);
    int expedite(@Param("activityId") long activityId);
}
