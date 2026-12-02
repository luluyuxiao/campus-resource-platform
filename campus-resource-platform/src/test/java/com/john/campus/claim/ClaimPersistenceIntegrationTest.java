package com.john.campus.claim;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.john.campus.claim.ClaimGate.Decision;
import com.john.campus.claim.ClaimGate.Draft;
import com.john.campus.claim.ClaimGate.Snapshot;
import com.john.campus.common.ErrorCode;
import com.john.campus.config.MyBatisConfig;
import com.john.campus.entity.LimitedClaimActivity;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.ClaimMapper;
import com.john.campus.mapper.ClaimMapper.Order;
import com.john.campus.mapper.ClaimMapper.Status;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@MybatisTest
@Import({MyBatisConfig.class, ClaimGate.class, ClaimPersistence.class, ClaimPersistenceIntegrationTest.RedisFixture.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named = "MYSQL_CLAIM_TEST_URL", matches = "jdbc:mysql:.+")
@EnabledIfEnvironmentVariable(named = "CLAIM_TEST_REDIS_PORT", matches = "[1-9][0-9]{0,4}")
@TestPropertySource(properties = {
        "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
        "spring.datasource.url=${MYSQL_CLAIM_TEST_URL}",
        "spring.datasource.username=${MYSQL_TEST_USERNAME:root}",
        "spring.datasource.password=${MYSQL_TEST_PASSWORD:}",
        "mybatis.mapper-locations=classpath*:mapper/**/*.xml",
        "mybatis.type-aliases-package=com.john.campus.entity",
        "mybatis.configuration.map-underscore-to-camel-case=true",
        "app.limited-claims.enabled=true"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql("/sql/audit-account-test-schema.sql")
class ClaimPersistenceIntegrationTest {
    private static final long FIRST_USER = 10001L;
    private static final long SECOND_USER = 10002L;
    private final List<String> keys = new ArrayList<>();

    @Autowired private ClaimPersistence persistence;
    @Autowired private ClaimMapper mapper;
    @Autowired private ClaimGate gate;
    @Autowired private StringRedisTemplate redis;
    @Autowired private JdbcTemplate jdbc;

    @BeforeAll
    static void initializeDedicatedSchema(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).matches("campushub_[a-z0-9_]+_claim_test");
        Path migration = Path.of("sql/migrations/20261202_limited_claims.sql");
        if (!Files.isRegularFile(migration)) migration = Path.of("..").resolve(migration);
        new ResourceDatabasePopulator(new FileSystemResource(migration))
                .execute(Objects.requireNonNull(jdbc.getDataSource()));
    }

    @BeforeEach
    void clearPreviousFixtureRows() {
        jdbc.execute("DROP TRIGGER IF EXISTS claim_test_reject_completion");
        jdbc.update("DELETE FROM limited_claim_order");
        jdbc.update("DELETE FROM limited_claim_activity");
    }

    @AfterEach
    void deleteOnlyThisTestsRedisKeys() {
        if (!keys.isEmpty()) redis.delete(keys);
    }

    @Test
    void insertFailureShouldRollBackTheCapacityReservationAndKeepTheRedisDraftRecoverable() {
        LimitedClaimActivity source = openActivity(2);
        LimitedClaimActivity target = openActivity(2);
        Draft original = reserveInRedis(source, FIRST_USER, id());
        Order sourceOrder = persistence.admit(source.getId(), FIRST_USER, original);
        Draft conflicting = reserveInRedis(target, SECOND_USER, sourceOrder.requestId());

        assertThatThrownBy(() -> persistence.admit(target.getId(), SECOND_USER, conflicting))
                .isInstanceOf(DuplicateKeyException.class);

        assertCounters(source, 1, 0);
        assertCounters(target, 0, 0);
        assertThat(mapper.findRequest(sourceOrder.requestId())).isEqualTo(sourceOrder);
        assertThat(mapper.findOrder(target.getId(), SECOND_USER)).isNull();
        assertThat(mapper.pendingJobs(target.getId())).isEmpty();
        assertThat(gate.pending(target.getId(), SECOND_USER, conflicting)).isTrue();
    }

    @Test
    void concurrentAndRepeatedConsumptionShouldCommitOnlyOneClaim() throws Exception {
        LimitedClaimActivity activity = openActivity(3);
        Order order = persistence.admit(activity.getId(), FIRST_USER, reserveInRedis(activity, FIRST_USER, id()));
        assertThat(order.status()).isEqualTo(Status.PENDING);
        assertCounters(activity, 1, 0);

        var ready = new CountDownLatch(2);
        var begin = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> fulfillAfter(ready, begin, order.requestId()));
            var second = pool.submit(() -> fulfillAfter(ready, begin, order.requestId()));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            begin.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(persistence.fulfill(order.requestId())).isTrue();
        assertThat(persistence.fulfill(id())).isFalse();
        assertCounters(activity, 1, 1);
        assertThat(mapper.ordersForActivity(activity.getId())).singleElement()
                .satisfies(saved -> assertThat(saved.status()).isEqualTo(Status.CLAIMED));
        assertThat(mapper.pendingJobs(activity.getId())).isEmpty();
    }

    @Test
    void consumerStatusWriteFailureShouldRollBackAndAllowALaterDeliveryToComplete() {
        LimitedClaimActivity activity = openActivity(2);
        Order order = persistence.admit(activity.getId(), FIRST_USER, reserveInRedis(activity, FIRST_USER, id()));
        jdbc.execute("""
                CREATE TRIGGER claim_test_reject_completion AFTER UPDATE ON limited_claim_order FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'synthetic claim completion failure'
                """);
        try {
            assertThatThrownBy(() -> persistence.fulfill(order.requestId()))
                    .isInstanceOf(DataAccessException.class)
                    .hasRootCauseMessage("synthetic claim completion failure");
            assertCounters(activity, 1, 0);
            assertThat(mapper.findRequest(order.requestId())).isEqualTo(order);
            assertThat(mapper.pendingJobs(activity.getId())).singleElement()
                    .satisfies(job -> assertThat(job.requestId()).isEqualTo(order.requestId()));
        } finally {
            jdbc.execute("DROP TRIGGER claim_test_reject_completion");
        }

        assertThat(persistence.fulfill(order.requestId())).isTrue();
        assertCounters(activity, 1, 1);
        assertThat(mapper.findRequest(order.requestId()).status()).isEqualTo(Status.CLAIMED);
    }

    @Test
    void gateRecoveryShouldRebuildRegisteredCapacityFenceOldDraftsAndStillFulfillKnownOrders() {
        LimitedClaimActivity activity = openActivity(3);
        Draft remembered = reserveInRedis(activity, FIRST_USER, id());
        Order registered = persistence.admit(activity.getId(), FIRST_USER, remembered);
        Draft stale = reserveInRedis(activity, SECOND_USER, id());
        assertThat(redis.delete(gateKey(activity.getId()))).isTrue();
        assertThat(gate.snapshot(activity.getId())).isNull();

        persistence.restoreGate(activity.getId());

        String replacementEpoch = mapper.findActivity(activity.getId()).getEpoch();
        assertThat(replacementEpoch).isNotEqualTo(remembered.epoch());
        assertThat(gate.snapshot(activity.getId())).isEqualTo(new Snapshot(replacementEpoch, 0, 2));
        var repeat = gate.hold(activity.getId(), FIRST_USER, id());
        assertThat(repeat.decision()).isEqualTo(Decision.REPEAT);
        assertThat(repeat.draft().requestId()).isEqualTo(registered.requestId());
        assertThat(repeat.draft().requestedAt()).isEqualTo(registered.requestedAt());
        assertThat(gate.settle(activity.getId(), SECOND_USER, stale, false)).isFalse();
        assertThatThrownBy(() -> persistence.admit(activity.getId(), SECOND_USER, stale))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(ErrorCode.CLAIM_UNAVAILABLE.getCode());
        assertThat(mapper.findOrder(activity.getId(), SECOND_USER)).isNull();
        assertThat(gate.snapshot(activity.getId())).isEqualTo(new Snapshot(replacementEpoch, 0, 2));
        assertThat(persistence.fulfill(registered.requestId())).isTrue();
        assertCounters(activity, 1, 1);
    }

    private LimitedClaimActivity openActivity(int capacity) {
        long now = Instant.now().toEpochMilli();
        var activity = new LimitedClaimActivity();
        activity.setTitle("领取事务测试");
        activity.setDescription("合成测试数据");
        activity.setTotal(capacity);
        activity.setStartsAt(now - 60_000);
        activity.setEndsAt(now + 120_000);
        activity.setEpoch(id());
        activity.setCreatedBy(90001L);
        assertThat(mapper.insertActivity(activity)).isEqualTo(1);
        keys.add(gateKey(activity.getId()));
        gate.restore(activity.getId(), activity.getEpoch(), activity.getStartsAt(), activity.getEndsAt(), capacity, List.of());
        return activity;
    }

    private Draft reserveInRedis(LimitedClaimActivity activity, long user, String request) {
        var hold = gate.hold(activity.getId(), user, request);
        assertThat(hold.decision()).isEqualTo(Decision.RESERVED);
        return hold.draft();
    }

    private void assertCounters(LimitedClaimActivity activity, int reserved, int claimed) {
        LimitedClaimActivity stored = mapper.findActivity(activity.getId());
        assertThat(stored.getReserved()).isEqualTo(reserved);
        assertThat(stored.getClaimed()).isEqualTo(claimed);
    }

    private boolean fulfillAfter(CountDownLatch ready, CountDownLatch begin, String requestId) throws InterruptedException {
        ready.countDown();
        assertThat(begin.await(5, TimeUnit.SECONDS)).isTrue();
        return persistence.fulfill(requestId);
    }

    private static String gateKey(long id) {
        return "crp:limited-claim:gate:" + id;
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RedisFixture {
        @Bean
        LettuceConnectionFactory claimTestRedisConnection() {
            int port = Integer.parseInt(System.getenv("CLAIM_TEST_REDIS_PORT"));
            assertThat(port).isBetween(1024, 65535).isNotEqualTo(6379);
            var config = new RedisStandaloneConfiguration("127.0.0.1", port);
            var client = LettuceClientConfiguration.builder()
                    .commandTimeout(Duration.ofSeconds(3)).shutdownTimeout(Duration.ZERO).build();
            return new LettuceConnectionFactory(config, client);
        }

        @Bean
        StringRedisTemplate claimTestRedis(LettuceConnectionFactory connection) {
            return new StringRedisTemplate(connection);
        }
    }
}
