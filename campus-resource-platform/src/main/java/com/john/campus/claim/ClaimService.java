package com.john.campus.claim;

import com.john.campus.claim.ClaimGate.Draft;
import com.john.campus.common.ErrorCode;
import com.john.campus.entity.LimitedClaimActivity;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.ClaimMapper;
import com.john.campus.mapper.ClaimMapper.Job;
import com.john.campus.mapper.ClaimMapper.Order;
import com.john.campus.mapper.ClaimMapper.Status;
import jakarta.annotation.PostConstruct;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "app.limited-claims.enabled", havingValue = "true")
public class ClaimService {
    public record Ticket(String requestId, Status status, long requestedAt) {}
    public record Activity(long id, String title, String description, int total, int reserved, int claimed,
                           long startsAt, long endsAt, Ticket ticket) {}
    public record ActivityPage(List<Activity> records, Long nextBeforeId, long serverTime) {}
    public record NewActivity(String title, String description, int total, long startsAt, long endsAt) {}

    private static final Logger log = LoggerFactory.getLogger(ClaimService.class);
    private static final Duration CLAIM_THROTTLE = Duration.ofSeconds(1);
    private static final Duration MAX_FUTURE = Duration.ofDays(366);

    private final ClaimMapper mapper;
    private final ClaimGate gate;
    private final ClaimPersistence persistence;
    private final StringRedisTemplate redis;
    private final Clock clock = Clock.systemUTC();
    private final Semaphore synchronousAdmissions = new Semaphore(4);

    public ClaimService(ClaimMapper mapper, ClaimGate gate, ClaimPersistence persistence, StringRedisTemplate redis) {
        this.mapper = mapper;
        this.gate = gate;
        this.persistence = persistence;
        this.redis = redis;
    }

    @PostConstruct
    void requireMigration() {
        mapper.findActivity(0);
        mapper.findRequest("00000000-0000-0000-0000-000000000000");
    }

    public Activity create(NewActivity form, long actor) {
        long now = clock.millis();
        if (form.startsAt() < 0 || form.startsAt() >= form.endsAt() || form.endsAt() <= now
                || form.endsAt() > now + MAX_FUTURE.toMillis()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "活动结束时间应在开始时间之后，且在未来一年内");
        }
        var activity = new LimitedClaimActivity();
        activity.setTitle(form.title().strip());
        activity.setDescription(form.description().strip());
        activity.setTotal(form.total());
        activity.setStartsAt(form.startsAt());
        activity.setEndsAt(form.endsAt());
        activity.setEpoch(UUID.randomUUID().toString());
        activity.setCreatedBy(actor);
        mapper.insertActivity(activity);
        // A crashed or disconnected process is repaired by the sweeper after the insert commits.
        if (form.startsAt() <= now + 30_000) {
            try {
                persistence.restoreGate(activity.getId());
            } catch (RuntimeException ex) {
                log.warn("活动等待初始化领取入口, activityId={}, cause={}", activity.getId(), ex.getClass().getSimpleName());
            }
        }
        return view(activity, null);
    }

    public ActivityPage list(Long beforeId, Long viewer) {
        List<LimitedClaimActivity> rows = mapper.listActivities(beforeId);
        Map<Long, Order> orders = viewer == null || rows.isEmpty() ? Map.of() : mapper.ordersForUser(viewer,
                rows.stream().map(LimitedClaimActivity::getId).toList()).stream()
                .collect(Collectors.toMap(Order::activityId, Function.identity()));
        List<Activity> activities = rows.stream().map(activity -> view(activity, ticket(orders.get(activity.getId())))).toList();
        Long nextBefore = rows.size() == 20 ? rows.get(rows.size() - 1).getId() : null;
        return new ActivityPage(activities, nextBefore, clock.millis());
    }

    public Ticket status(long activityId, long userId) {
        return ticket(mapper.findOrder(activityId, userId));
    }

    public Ticket claim(long activityId, long userId) {
        ClaimGate.Hold hold;
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("crp:limited-claim:rate:" + userId,
                    "1", CLAIM_THROTTLE))) {
                throw new BusinessException(ErrorCode.RATE_LIMITED, "领取请求过于频繁，请稍后重试");
            }
            hold = gate.hold(activityId, userId, UUID.randomUUID().toString());
        } catch (DataAccessException ex) {
            return durableLookupOrFail(activityId, userId);
        }
        return switch (hold.decision()) {
            case RESERVED, REPEAT -> recordDraft(activityId, userId, hold.draft());
            case CLOSED -> throw new BusinessException(ErrorCode.CLAIM_NOT_OPEN);
            case SOLD_OUT -> throw new BusinessException(ErrorCode.CLAIM_SOLD_OUT);
            case UNAVAILABLE -> durableLookupOrFail(activityId, userId);
        };
    }

    private Ticket recordDraft(long activityId, long userId, Draft draft) {
        // A hot activity serializes writes on one SQL row. Excess work stays in Redis for the sweeper.
        if (!synchronousAdmissions.tryAcquire()) throw new BusinessException(ErrorCode.CLAIM_UNAVAILABLE);
        // Never refund after an unknown database outcome. Redis recovery scans and retries this exact draft.
        try {
            return ticket(persistDraft(activityId, userId, draft));
        } catch (DataAccessException ex) {
            log.warn("领取暂占等待持久化, activityId={}, cause={}", activityId, ex.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.CLAIM_UNAVAILABLE);
        } finally {
            synchronousAdmissions.release();
        }
    }

    Order persistDraft(long activityId, long userId, Draft draft) {
        Order order = persistence.admit(activityId, userId, draft);
        if (order.requestId().equals(draft.requestId())) {
            try {
                gate.settle(activityId, userId, draft, true);
            } catch (RuntimeException ex) {
                log.warn("已持久化领取等待 Redis 整理, activityId={}, cause={}", activityId, ex.getClass().getSimpleName());
            }
        }
        return order;
    }

    private Ticket durableLookupOrFail(long activityId, long userId) {
        Ticket existing = status(activityId, userId);
        if (existing != null) return existing;
        LimitedClaimActivity activity = requireActivity(activityId);
        try {
            long now = gate.now();
            if (now < activity.getStartsAt() || now >= activity.getEndsAt()) {
                throw new BusinessException(ErrorCode.CLAIM_NOT_OPEN);
            }
        } catch (DataAccessException ex) {
            throw new BusinessException(ErrorCode.CLAIM_UNAVAILABLE);
        }
        throw new BusinessException(ErrorCode.CLAIM_UNAVAILABLE);
    }

    public List<Job> jobs(long activityId) {
        requireActivity(activityId);
        return mapper.pendingJobs(activityId);
    }

    public int expedite(long activityId) {
        requireActivity(activityId);
        return mapper.expedite(activityId);
    }

    private LimitedClaimActivity requireActivity(long activityId) {
        LimitedClaimActivity activity = mapper.findActivity(activityId);
        if (activity == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "领取活动不存在");
        return activity;
    }

    private static Activity view(LimitedClaimActivity activity, Ticket ticket) {
        return new Activity(activity.getId(), activity.getTitle(), activity.getDescription(), activity.getTotal(),
                activity.getReserved(), activity.getClaimed(), activity.getStartsAt(), activity.getEndsAt(), ticket);
    }

    private static Ticket ticket(Order order) {
        return order == null ? null : new Ticket(order.requestId(), order.status(), order.requestedAt());
    }
}
