package com.john.campus.claim;

import com.john.campus.claim.ClaimGate.Draft;
import com.john.campus.claim.ClaimGate.Entry;
import com.john.campus.common.ErrorCode;
import com.john.campus.entity.LimitedClaimActivity;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.ClaimMapper;
import com.john.campus.mapper.ClaimMapper.Order;
import com.john.campus.mapper.ClaimMapper.Status;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@ConditionalOnProperty(name = "app.limited-claims.enabled", havingValue = "true")
public class ClaimPersistence {
    private static final Logger log = LoggerFactory.getLogger(ClaimPersistence.class);

    private final ClaimMapper mapper;
    private final ClaimGate gate;

    public ClaimPersistence(ClaimMapper mapper, ClaimGate gate) {
        this.mapper = mapper;
        this.gate = gate;
    }

    /** Only a committed row represents an accepted claim. The same row drives Rabbit retry. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Order admit(long activityId, long userId, Draft draft) {
        LimitedClaimActivity activity = requireActivity(activityId);
        Order existing = mapper.findOrder(activityId, userId);
        if (existing != null) {
            if (!existing.requestId().equals(draft.requestId())) release(activityId, userId, draft);
            return existing;
        }
        if (!activity.getEpoch().equals(draft.epoch()) || activity.isGateDrained()) {
            release(activityId, userId, draft);
            throw new BusinessException(ErrorCode.CLAIM_UNAVAILABLE);
        }
        // Revalidate the Redis marker under the same lock used by gate replacement and deterministic releases.
        if (!gate.pending(activityId, userId, draft)) throw new BusinessException(ErrorCode.CLAIM_UNAVAILABLE);
        if (draft.requestedAt() < activity.getStartsAt() || draft.requestedAt() >= activity.getEndsAt()) {
            release(activityId, userId, draft);
            throw new BusinessException(ErrorCode.CLAIM_NOT_OPEN);
        }
        if (!mapper.isEnabledUser(userId)) {
            release(activityId, userId, draft);
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (mapper.reserve(activityId, draft.epoch()) != 1) {
            release(activityId, userId, draft);
            throw new BusinessException(ErrorCode.CLAIM_SOLD_OUT);
        }

        var order = new Order(draft.requestId(), activityId, userId, draft.requestedAt(), Status.PENDING);
        mapper.insertOrder(order);
        return order;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void restoreGate(long activityId) {
        LimitedClaimActivity activity = requireActivity(activityId);
        if (activity.isGateDrained() || gate.now() >= activity.getEndsAt()) return;
        var current = gate.snapshot(activityId);
        if (current != null && current.epoch().equals(activity.getEpoch())) return;

        List<Order> orders = mapper.ordersForActivity(activityId);
        if (orders.size() != activity.getReserved()) throw new IllegalStateException("领取活动库存与订单不一致");
        String epoch = UUID.randomUUID().toString();
        if (mapper.setEpoch(activityId, epoch) != 1) throw new IllegalStateException("领取活动状态已变化");
        List<Entry> registered = orders.stream().map(order -> new Entry(order.userId(),
                new Draft(epoch, order.requestId(), order.requestedAt()))).toList();
        // A Redis write followed by SQL commit is safe: admit is fenced on the activity lock and epoch.
        gate.restore(activityId, epoch, activity.getStartsAt(), activity.getEndsAt(),
                activity.getTotal() - activity.getReserved(), registered);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean fulfill(String requestId) {
        Order reference = mapper.findRequest(requestId);
        if (reference == null) return false;
        if (reference.status() == Status.CLAIMED) return true;

        requireActivity(reference.activityId());
        Order current = mapper.lockRequest(requestId);
        if (current.status() == Status.CLAIMED) return true;
        if (mapper.incrementClaimed(current.activityId()) != 1 || mapper.complete(requestId) != 1) {
            throw new IllegalStateException("领取库存兑现失败");
        }
        return true;
    }

    private LimitedClaimActivity requireActivity(long id) {
        LimitedClaimActivity activity = mapper.lockActivity(id);
        if (activity == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "领取活动不存在");
        return activity;
    }

    private void release(long activityId, long userId, Draft draft) {
        // All callers hold the activity row lock so release cannot be overtaken by another admit.
        try {
            gate.settle(activityId, userId, draft, false);
        } catch (RuntimeException ex) {
            log.warn("领取暂占等待恢复, activityId={}, cause={}", activityId, ex.getClass().getSimpleName());
        }
    }
}
