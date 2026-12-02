package com.john.campus.claim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.john.campus.claim.ClaimGate.Decision;
import com.john.campus.claim.ClaimGate.Draft;
import com.john.campus.claim.ClaimGate.Entry;
import com.john.campus.claim.ClaimGate.Hold;
import com.john.campus.claim.ClaimGate.Snapshot;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

@EnabledIfEnvironmentVariable(named = "CLAIM_TEST_REDIS_PORT", matches = "[1-9][0-9]{0,4}")
class ClaimGateIntegrationTest {
    private static final int WORKERS = 24;
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate redis;
    private final List<String> keys = new ArrayList<>();
    private ClaimGate gate;

    @BeforeAll
    static void connectToIsolatedRedis() {
        int port = Integer.parseInt(System.getenv("CLAIM_TEST_REDIS_PORT"));
        assertThat(port).isBetween(1024, 65535).isNotEqualTo(6379);
        var config = new RedisStandaloneConfiguration("127.0.0.1", port);
        var client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(3)).shutdownTimeout(Duration.ZERO).build();
        connection = new LettuceConnectionFactory(config, client);
        connection.afterPropertiesSet();
        redis = new StringRedisTemplate(connection);
        assertThat(redis.execute((RedisCallback<String>) conn -> conn.ping())).isEqualTo("PONG");
    }

    @AfterEach
    void deleteOnlyThisTestsKeys() {
        if (!keys.isEmpty()) redis.delete(keys);
    }

    @BeforeEach
    void createGate() {
        gate = new ClaimGate(redis);
    }

    @AfterAll
    static void disconnect() {
        if (connection != null) connection.destroy();
    }

    @Test
    void concurrentUsersCannotReserveMoreThanTheRemainingCapacity() throws Exception {
        long activity = activityId();
        String epoch = open(activity, 7);

        List<Hold> holds = race(worker -> gate.hold(activity, worker + 1L, id()));

        assertThat(holds).filteredOn(hold -> hold.decision() == Decision.RESERVED).hasSize(7);
        assertThat(holds).filteredOn(hold -> hold.decision() == Decision.SOLD_OUT).hasSize(WORKERS - 7);
        assertThat(gate.snapshot(activity)).isEqualTo(new Snapshot(epoch, 7, 0));
        assertThat(gate.pendingDrafts(activity, 4)).hasSize(4);
        assertThat(gate.pendingDrafts(activity, WORKERS)).extracting(Entry::draft)
                .containsExactlyInAnyOrderElementsOf(holds.stream().map(Hold::draft).filter(draft -> draft != null).toList());
    }

    @Test
    void concurrentRequestsFromTheSameUserReuseOneStableDraft() throws Exception {
        long activity = activityId();
        String epoch = open(activity, 5);
        long before = redisTime();
        List<String> requests = IntStream.range(0, WORKERS).mapToObj(worker -> id()).toList();

        List<Hold> holds = race(worker -> gate.hold(activity, 13L, requests.get(worker)));

        assertThat(holds).filteredOn(hold -> hold.decision() == Decision.RESERVED).singleElement().satisfies(hold -> {
            Draft draft = hold.draft();
            assertThat(draft.epoch()).isEqualTo(epoch);
            assertThat(draft.requestId()).isIn(requests);
            assertThat(draft.requestedAt()).isBetween(before, redisTime());
            assertThat(holds).extracting(Hold::draft).containsOnly(draft);
            assertThat(gate.pendingDrafts(activity, 3)).containsExactly(new Entry(13L, draft));
        });
        assertThat(holds).filteredOn(hold -> hold.decision() == Decision.REPEAT).hasSize(WORKERS - 1);
        assertThat(gate.snapshot(activity)).isEqualTo(new Snapshot(epoch, 1, 4));
    }

    @Test
    void settlementShouldRejectOutdatedDraftsAndOnlyReleaseNonDurableReservations() {
        long activity = activityId();
        String epoch = open(activity, 2);
        Draft first = gate.hold(activity, 21L, id()).draft();
        Draft second = gate.hold(activity, 22L, id()).draft();
        Draft wrongRequest = new Draft(first.epoch(), id(), first.requestedAt());

        assertThat(gate.settle(activity, 21L, wrongRequest, false)).isFalse();
        assertThat(gate.snapshot(activity)).isEqualTo(new Snapshot(epoch, 2, 0));
        assertThat(gate.settle(activity, 21L, first, true)).isTrue();
        assertThat(gate.hold(activity, 21L, id())).isEqualTo(new Hold(Decision.REPEAT, first));
        assertThat(gate.pendingDrafts(activity, 5)).containsExactly(new Entry(22L, second));
        assertThat(gate.snapshot(activity)).isEqualTo(new Snapshot(epoch, 1, 0));

        assertThat(gate.settle(activity, 22L, second, false)).isTrue();
        assertThat(gate.settle(activity, 22L, second, false)).isFalse();
        assertThat(gate.snapshot(activity)).isEqualTo(new Snapshot(epoch, 0, 1));
        assertThat(gate.hold(activity, 22L, id()).decision()).isEqualTo(Decision.RESERVED);
    }

    @Test
    void claimWindowShouldUseRedisTimeAndLeaveClosedStockUnchanged() {
        long startsLater = activityId();
        long ended = activityId();
        long now = redisTime();
        String laterEpoch = id();
        String endedEpoch = id();
        gate.restore(startsLater, laterEpoch, now + 60_000, now + 120_000, 3, List.of());
        gate.restore(ended, endedEpoch, now - 120_000, now - 60_000, 3, List.of());

        assertThat(gate.hold(startsLater, 13L, id()).decision()).isEqualTo(Decision.CLOSED);
        assertThat(gate.hold(ended, 13L, id()).decision()).isEqualTo(Decision.CLOSED);
        assertThat(gate.snapshot(startsLater)).isEqualTo(new Snapshot(laterEpoch, 0, 3));
        assertThat(gate.snapshot(ended)).isEqualTo(new Snapshot(endedEpoch, 0, 3));
    }

    @Test
    void corruptedRedisTypeShouldNotBeOverwrittenOrReserveStock() {
        long activity = activityId();
        String key = key(activity);

        assertThat(gate.hold(activity, 13L, id())).isEqualTo(new Hold(Decision.UNAVAILABLE, null));
        assertThat(gate.snapshot(activity)).isNull();
        redis.opsForValue().set(key, "wrong-type");

        assertThatThrownBy(() -> gate.hold(activity, 13L, id())).isInstanceOf(DataAccessException.class);
        assertThat(redis.opsForValue().get(key)).isEqualTo("wrong-type");
    }

    @ParameterizedTest
    @CsvSource({"pending, not-an-integer", "epoch, malformed-epoch"})
    void corruptedRedisMetadataShouldBeRejectedBeforeMutatingStockOrWritingADraft(String field, String value) {
        long activity = activityId();
        open(activity, 4);
        String key = key(activity);
        redis.opsForHash().put(key, field, value);
        var before = redis.opsForHash().entries(key);

        assertThatThrownBy(() -> gate.hold(activity, 13L, id())).isInstanceOf(DataAccessException.class);

        assertThat(redis.opsForHash().entries(key)).isEqualTo(before);
    }

    private long activityId() {
        long activity = ThreadLocalRandom.current().nextLong(1L, 9_000_000_000_000L);
        keys.add(key(activity));
        return activity;
    }

    private String open(long activity, int remaining) {
        String epoch = id();
        long now = redisTime();
        gate.restore(activity, epoch, now - 60_000, now + 120_000, remaining, List.of());
        return epoch;
    }

    private static long redisTime() {
        return redis.execute((RedisCallback<Long>) conn -> conn.serverCommands().time(TimeUnit.MILLISECONDS));
    }

    private static String key(long activity) {
        return "crp:limited-claim:gate:" + activity;
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static List<Hold> race(IntFunction<Hold> operation) throws Exception {
        var ready = new CountDownLatch(WORKERS);
        var begin = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(WORKERS);
        try {
            List<Future<Hold>> futures = new ArrayList<>();
            for (int i = 0; i < WORKERS; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertThat(begin.await(5, TimeUnit.SECONDS)).isTrue();
                    return operation.apply(index);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            begin.countDown();
            List<Hold> results = new ArrayList<>();
            for (Future<Hold> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
