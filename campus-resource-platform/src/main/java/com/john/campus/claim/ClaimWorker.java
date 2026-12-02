package com.john.campus.claim;

import com.john.campus.common.ErrorCode;
import com.john.campus.entity.LimitedClaimActivity;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.ClaimMapper;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.limited-claims.enabled", havingValue = "true")
public class ClaimWorker {
    private static final Logger log = LoggerFactory.getLogger(ClaimWorker.class);
    private final ClaimMapper mapper;
    private final ClaimGate gate;
    private final ClaimService claims;
    private final ClaimPersistence persistence;
    private final ClaimRabbit rabbit;
    private long sweepCursor;

    public ClaimWorker(ClaimMapper mapper, ClaimGate gate, ClaimService claims, ClaimPersistence persistence,
                       ClaimRabbit rabbit) {
        this.mapper = mapper;
        this.gate = gate;
        this.claims = claims;
        this.persistence = persistence;
        this.rabbit = rabbit;
    }

    @Bean(defaultCandidate = false)
    static ThreadPoolTaskScheduler claimScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("limited-claim-");
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }

    @Scheduled(fixedDelayString = "${app.limited-claims.relay-delay-ms:1000}", scheduler = "claimScheduler")
    void dispatch() {
        for (ClaimMapper.Job job : mapper.due()) {
            if (Thread.currentThread().isInterrupted()) return;
            int delay = Math.min(120, 5 << Math.min(job.attempts(), 5));
            if (mapper.defer(job, delay) != 1) continue;
            String failure = rabbit.publish(job.requestId());
            if (failure != null) {
                mapper.recordPublishResult(job, failure);
                break;
            }
        }
    }

    @Scheduled(fixedDelayString = "${app.limited-claims.sweep-delay-ms:2000}", scheduler = "claimScheduler")
    void sweep() {
        long now = gate.now();
        List<LimitedClaimActivity> page = mapper.findGates(sweepCursor, now + 30_000);
        for (LimitedClaimActivity activity : page) {
            try {
                recover(activity, now);
            } catch (RuntimeException ex) {
                log.warn("领取入口等待恢复, activityId={}, cause={}", activity.getId(), ex.getClass().getSimpleName());
            }
        }
        sweepCursor = page.size() < 20 ? 0 : page.get(page.size() - 1).getId();
    }

    private void recover(LimitedClaimActivity activity, long now) {
        long id = activity.getId();
        var snapshot = gate.snapshot(id);
        if (now < activity.getEndsAt() && (snapshot == null || !activity.getEpoch().equals(snapshot.epoch()))) {
            persistence.restoreGate(id);
            return;
        }
        if (snapshot != null && snapshot.pending() > 0) {
            for (var entry : gate.pendingDrafts(id, 48)) {
                try {
                    claims.persistDraft(id, entry.userId(), entry.draft());
                } catch (BusinessException ex) {
                    if (ex.getCode() == ErrorCode.CLAIM_UNAVAILABLE.getCode()) continue;
                    // Admission released these deterministic denials while holding the activity lock.
                    if (ex.getCode() != ErrorCode.CLAIM_NOT_OPEN.getCode() && ex.getCode() != ErrorCode.FORBIDDEN.getCode()
                            && ex.getCode() != ErrorCode.CLAIM_SOLD_OUT.getCode()) throw ex;
                }
            }
        }
        if (now >= activity.getEndsAt() && (snapshot == null || gate.retire(id, snapshot.epoch()))) {
            mapper.markDrained(id, activity.getEpoch());
        }
    }
}
