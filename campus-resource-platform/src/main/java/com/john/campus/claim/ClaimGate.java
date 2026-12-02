package com.john.campus.claim;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.limited-claims.enabled", havingValue = "true")
public class ClaimGate {
    public static final int MAX_SEATS = 1000;
    private static final String PREFIX = "crp:limited-claim:gate:";
    private static final DefaultRedisScript<List> HOLD = script("claim-hold", List.class);
    private static final DefaultRedisScript<Long> SETTLE = script("claim-settle", Long.class);
    private static final DefaultRedisScript<Long> RESTORE = script("claim-restore", Long.class);
    private static final DefaultRedisScript<Long> RETIRE = script("claim-retire", Long.class);

    public enum Decision { RESERVED, REPEAT, CLOSED, SOLD_OUT, UNAVAILABLE }

    public record Draft(String epoch, String requestId, long requestedAt) {
        private String payload() {
            return requestId + ":" + requestedAt;
        }
    }

    public record Entry(long userId, Draft draft) {}
    public record Snapshot(String epoch, int pending, int remaining) {}
    public record Hold(Decision decision, Draft draft) {}

    private final StringRedisTemplate redis;
    private final HashOperations<String, String, String> hash;

    public ClaimGate(StringRedisTemplate redis) {
        this.redis = redis;
        this.hash = redis.opsForHash();
    }

    public Hold hold(long activityId, long userId, String requestId) {
        requireUuid(requestId);
        List<?> result = redis.execute(HOLD, List.of(key(activityId)), String.valueOf(userId), requestId);
        if (result == null || result.isEmpty()) throw new IllegalStateException("领取入口未返回结果");
        Decision decision = Decision.valueOf((String) result.get(0));
        Draft draft = result.size() == 3 ? parseDraft((String) result.get(1), (String) result.get(2)) : null;
        return new Hold(decision, draft);
    }

    long now() {
        Long millis = redis.execute((RedisCallback<Long>) connection -> connection.serverCommands().time(TimeUnit.MILLISECONDS));
        if (millis == null) throw new IllegalStateException("无法取得领取入口时间");
        return millis;
    }

    public void restore(long activityId, String epoch, long startsAt, long endsAt, int remaining,
                        List<Entry> registered) {
        requireUuid(epoch);
        if (startsAt >= endsAt || remaining < 0 || remaining + registered.size() > MAX_SEATS) {
            throw new IllegalArgumentException("恢复领取活动时的库存或时间不合法");
        }
        List<String> fields = new ArrayList<>(List.of("epoch", epoch, "starts", Long.toString(startsAt),
                "ends", Long.toString(endsAt), "remaining", Integer.toString(remaining), "pending", "0"));
        for (Entry entry : registered) {
            requireUuid(entry.draft().requestId());
            fields.add(userField(entry.userId()));
            fields.add("D:" + entry.draft().payload());
        }
        redis.execute(RESTORE, List.of(key(activityId)), fields.toArray());
    }

    public Snapshot snapshot(long activityId) {
        List<String> fields = hash.multiGet(key(activityId), List.of("epoch", "pending", "remaining"));
        if (fields.get(0) == null) return null;
        requireUuid(fields.get(0));
        int pending = Integer.parseInt(fields.get(1));
        int remaining = Integer.parseInt(fields.get(2));
        if (pending < 0 || remaining < 0 || (long) pending + remaining > MAX_SEATS) {
            throw new IllegalStateException("领取入口的库存状态无效");
        }
        return new Snapshot(fields.get(0), pending, remaining);
    }

    public boolean pending(long activityId, long userId, Draft draft) {
        List<String> fields = hash.multiGet(key(activityId), List.of("epoch", userField(userId)));
        return draft.epoch().equals(fields.get(0)) && ("P:" + draft.payload()).equals(fields.get(1));
    }

    public List<Entry> pendingDrafts(long activityId, int limit) {
        String epoch = hash.get(key(activityId), "epoch");
        if (epoch == null) return List.of();
        List<Entry> pending = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions().match("u:*").count(64).build();
        try (var cursor = hash.scan(key(activityId), options)) {
            while (pending.size() < limit && cursor.hasNext()) {
                var field = cursor.next();
                if (field.getValue().startsWith("P:")) {
                    pending.add(new Entry(Long.parseLong(field.getKey().substring(2)), parseDraft(epoch, field.getValue())));
                }
            }
        }
        return pending;
    }

    public boolean settle(long activityId, long userId, Draft draft, boolean durable) {
        Long updated = redis.execute(SETTLE, List.of(key(activityId)), Long.toString(userId), draft.epoch(),
                draft.payload(), durable ? "durable" : "release");
        return Long.valueOf(1).equals(updated);
    }

    boolean retire(long activityId, String epoch) {
        return Long.valueOf(1).equals(redis.execute(RETIRE, List.of(key(activityId)), epoch));
    }

    private static Draft parseDraft(String epoch, String value) {
        if (value.length() < 40 || value.charAt(38) != ':' || !value.startsWith("P:") && !value.startsWith("D:")) {
            throw new IllegalStateException("领取事件格式无效");
        }
        requireUuid(epoch);
        String requestId = value.substring(2, 38);
        requireUuid(requestId);
        return new Draft(epoch, requestId, Long.parseLong(value.substring(39)));
    }

    static void requireUuid(String value) {
        if (value == null || value.length() != 36 || !UUID.fromString(value).toString().equals(value)) {
            throw new IllegalArgumentException("领取事件标识无效");
        }
    }

    private static String key(long activityId) {
        return PREFIX + activityId;
    }

    private static String userField(long userId) {
        return "u:" + userId;
    }

    private static <T> DefaultRedisScript<T> script(String name, Class<T> resultType) {
        var script = new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource("lua/" + name + ".lua"));
        script.setResultType(resultType);
        return script;
    }
}
