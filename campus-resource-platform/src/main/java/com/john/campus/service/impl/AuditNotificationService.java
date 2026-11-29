package com.john.campus.service.impl;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.User;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.AuditNotificationMapper;
import com.john.campus.mapper.AuditNotificationMapper.DeadLetter;
import com.john.campus.mapper.AuditNotificationMapper.Message;
import com.john.campus.mapper.AuditNotificationMapper.Pending;
import com.john.campus.mapper.UserMapper;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class AuditNotificationService {
    private static final Logger log = LoggerFactory.getLogger(AuditNotificationService.class);
    private static final int MAX_ATTEMPTS = 12;
    private static final int BATCH_SIZE = 16;
    private static final int ACK_WAIT_SECONDS = 120;

    private enum Mode { OFF, LOCAL, RABBITMQ }

    public record Inbox(boolean enabled, List<Message> messages) {}

    private final AuditNotificationMapper mapper;
    private final UserMapper users;
    private final ObjectProvider<AuditNotificationRabbit> rabbit;
    private final Mode mode;

    public AuditNotificationService(AuditNotificationMapper mapper, UserMapper users,
                                    ObjectProvider<AuditNotificationRabbit> rabbit,
                                    @Value("${app.audit-notifications.mode:off}") String mode) {
        this.mapper = mapper;
        this.users = users;
        this.rabbit = rabbit;
        this.mode = Mode.valueOf(mode.toUpperCase(Locale.ROOT));
    }

    @PostConstruct
    void requireMigrationWhenEnabled() {
        if (enabled()) mapper.exists(0L);
    }

    /** 在发起方的审核事务内保存消息。查询出的 revision 是该事务刚写入的版本。 */
    public void capture(long auditRecordId) {
        if (enabled() && mapper.capture(auditRecordId) != 1) {
            throw new IllegalStateException("审核通知登记失败");
        }
    }

    public Inbox inbox(Long beforeId, int limit) {
        long userId = requireEnabledUser();
        return new Inbox(enabled(), enabled() ? mapper.inbox(userId, beforeId, limit) : List.of());
    }

    public void markRead(long id) {
        long userId = requireEnabledUser();
        if (enabled()) mapper.markRead(id, userId);
    }

    public List<DeadLetter> deadLetters(Long beforeId, int limit) {
        return enabled() ? mapper.deadLetters(beforeId, limit) : List.of();
    }

    public void replay(long id, long actor) {
        if (!enabled() || mapper.replay(id, actor) != 1) {
            throw new BusinessException(ErrorCode.RESOURCE_STATUS_INVALID, "该通知当前不可重试");
        }
    }

    /** 在消费者从回调返回前提交这一条更新。晚到或重复消息共享同一个 ID。 */
    boolean deliver(long id) {
        return mapper.deliver(id) == 1 || mapper.exists(id);
    }

    @Scheduled(fixedDelayString = "${app.audit-notifications.poll-delay-ms:3000}",
            scheduler = "auditNotificationScheduler")
    void dispatchDue() {
        if (!enabled()) return;
        for (Pending pending : mapper.due(BATCH_SIZE)) {
            if (Thread.currentThread().isInterrupted()) return;
            if (pending.attempts() >= MAX_ATTEMPTS) {
                if (mapper.markDead(pending) == 1) {
                    log.warn("审核通知等待重放: eventId={}, attempts={}", pending.id(), pending.attempts());
                }
                continue;
            }
            String token = UUID.randomUUID().toString();
            if (mapper.claim(pending, token) == 1) {
                dispatch(pending, token);
            }
        }
    }

    private void dispatch(Pending pending, String token) {
        int confirmWait = ACK_WAIT_SECONDS;
        String error = null;
        try {
            if (mode == Mode.LOCAL) {
                deliver(pending.id());
            } else {
                rabbit.getObject().publish(pending.id(), token);
            }
        } catch (RuntimeException ex) {
            error = "DELIVERY_UNCONFIRMED";
            confirmWait = Math.min(300, 1 << Math.min(pending.attempts() + 2, 9));
            log.warn("审核通知等待重试: eventId={}, attempt={}, cause={}",
                    pending.id(), pending.attempts() + 1, ex.getClass().getSimpleName());
        }
        mapper.defer(pending.id(), token, confirmWait, error);
    }

    private long requireEnabledUser() {
        long userId = UserContextHolder.getRequiredUserId();
        User user = users.selectById(userId);
        if (user == null || !user.isNormal()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return userId;
    }

    private boolean enabled() {
        return mode != Mode.OFF;
    }
}
