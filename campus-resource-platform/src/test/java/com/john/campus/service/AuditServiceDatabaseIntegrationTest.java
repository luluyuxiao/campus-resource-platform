package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.LoginUser;
import com.john.campus.common.PageResult;
import com.john.campus.common.UserContextHolder;
import com.john.campus.config.MyBatisConfig;
import com.john.campus.dto.AuditApproveDTO;
import com.john.campus.dto.AuditRejectDTO;
import com.john.campus.dto.PageQuery;
import com.john.campus.dto.ResourceOfflineDTO;
import com.john.campus.dto.ResourceUpdateDTO;
import com.john.campus.entity.AuditRecord;
import com.john.campus.entity.Resource;
import com.john.campus.entity.User;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.AuditNotificationMapper;
import com.john.campus.mapper.AuditNotificationMapper.Message;
import com.john.campus.mapper.AuditRecordMapper;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.mapper.SearchIndexMapper;
import com.john.campus.mapper.SearchIndexMapper.Job;
import com.john.campus.mapper.UserMapper;
import com.john.campus.search.SearchIndexOperations;
import com.john.campus.service.impl.AdminAuthorization;
import com.john.campus.service.impl.AuditNotificationRabbit;
import com.john.campus.service.impl.AuditNotificationService;
import com.john.campus.service.impl.AuditServiceImpl;
import com.john.campus.service.impl.FavoriteServiceImpl;
import com.john.campus.service.impl.RankingServiceImpl;
import com.john.campus.service.impl.ResourceServiceImpl;
import com.john.campus.service.impl.SearchServiceImpl;
import com.john.campus.vo.AuditRecordVO;
import com.john.campus.vo.AuditResultVO;
import com.john.campus.vo.PendingReviewResourceVO;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 审核服务数据库集成测试：使用本机 MySQL 执行真实 MyBatis XML，验证状态机、事务和审核记录留痕。
 */
@MybatisTest
@Import({MyBatisConfig.class, AdminAuthorization.class, AuditServiceImpl.class, RankingServiceImpl.class,
        ResourceServiceImpl.class, FavoriteServiceImpl.class, SearchServiceImpl.class, SpaceAccess.class,
        AuditServiceDatabaseIntegrationTest.NotificationFixture.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
        "spring.datasource.url=${MYSQL_TEST_URL:jdbc:mysql://localhost:3306/campus_resource_platform_audit_test?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true&createDatabaseIfNotExist=true}",
        "spring.datasource.username=${MYSQL_TEST_USERNAME:${MYSQL_USERNAME:root}}",
        "spring.datasource.password=${MYSQL_TEST_PASSWORD:${MYSQL_PASSWORD:}}",
        "app.audit-notifications.mode=local",
        "mybatis.mapper-locations=classpath*:mapper/**/*.xml",
        "mybatis.type-aliases-package=com.john.campus.entity",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql(scripts = {"/sql/resource-db-test-schema.sql", "/sql/audit-account-test-schema.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
class AuditServiceDatabaseIntegrationTest {

    private static final long ADMIN_USER_ID = 90001L;
    private static final long STUDENT_USER_ID = 10001L;
    private static final long OTHER_STUDENT_USER_ID = 10002L;
    private static final long CATEGORY_ID = 10L;
    private static final String OLD_ATTEMPT = "00000000-0000-0000-0000-000000000001";
    private static final String CURRENT_ATTEMPT = "00000000-0000-0000-0000-000000000002";

    @Autowired
    private AuditService auditService;

    @Autowired
    private ResourceMapper resourceMapper;

    @Autowired
    private AuditRecordMapper auditRecordMapper;

    @Autowired
    private AuditNotificationMapper notificationMapper;

    @Autowired
    private SearchIndexMapper searchIndexMapper;

    @Autowired
    private SearchIndexOperations searchIndexOperations;

    @Autowired
    private AuditNotificationService notifications;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ResourceService resourceService;

    @Autowired
    private FavoriteService favoriteService;

    @Autowired
    private SearchService searchService;

    /**
     * 数据库集成测试只验证 MyBatis 与事务，不读取真实磁盘文件。
     */
    @MockitoBean
    private FileStorageService fileStorageService;

    /**
     * 文件可用性门禁由独立专项测试覆盖，本切片只验证审核状态机和数据库事务。
     */
    @MockitoBean
    private FileAvailabilityService fileAvailabilityService;

    static void requireDedicatedAuditTestSchema(JdbcTemplate jdbcTemplate) {
        // 本类的 @Sql 会重建表，先检查连接实际选中的库名。
        String schema = jdbcTemplate.queryForObject("SELECT DATABASE()", String.class);
        assertThat(schema).as("审核集成测试需要专用 schema")
                .matches("(campus_resource_platform|campushub_[a-z0-9_]+)_audit_(test|fixture)");
    }

    @BeforeAll
    static void initializeSearchIndexSchema(@Autowired JdbcTemplate jdbcTemplate) {
        requireDedicatedAuditTestSchema(jdbcTemplate);
        new ResourceDatabasePopulator(new ClassPathResource("sql/resource-search-test-schema.sql"))
                .execute(Objects.requireNonNull(jdbcTemplate.getDataSource()));
    }

    @BeforeEach
    void clearAuditNotifications() {
        jdbcTemplate.update("DELETE FROM audit_notification");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class NotificationFixture {
        @Bean
        SearchIndexOperations searchIndexOperations(SearchIndexMapper jobs, ResourceMapper resources) {
            return new SearchIndexOperations(jobs, resources, true);
        }

        @Bean("auditNotificationScheduler")
        TaskScheduler auditNotificationScheduler() {
            // 测试显式触发投递，后台调度不会抢先改写组装中的收件箱数据。
            TaskScheduler scheduler = mock(TaskScheduler.class);
            when(scheduler.getClock()).thenReturn(Clock.systemUTC());
            return scheduler;
        }

        @Bean
        AuditNotificationService auditNotificationService(JdbcTemplate jdbcTemplate, AuditNotificationMapper mapper,
                                                          UserMapper users, ObjectProvider<AuditNotificationRabbit> rabbit,
                                                          @Value("${app.audit-notifications.mode}") String mode) {
            // 服务在 @PostConstruct 检查表；DDL 必须先执行专用库校验，再进入 Bean 初始化。
            requireDedicatedAuditTestSchema(jdbcTemplate);
            new ResourceDatabasePopulator(new ClassPathResource("sql/audit-notification-test-schema.sql"))
                    .execute(Objects.requireNonNull(jdbcTemplate.getDataSource()));
            return new AuditNotificationService(mapper, users, rabbit, mode);
        }
    }

    @AfterEach
    void clearUserContext() {
        // 审核服务依赖登录上下文判断管理员权限，测试后必须清理 ThreadLocal。
        UserContextHolder.clear();
    }

    @Test
    void shouldOnlyReplaceAndRequeueTheSearchJobWhenItsRevisionIncreases() {
        long resourceId = 98001L;
        jdbcTemplate.update("DELETE FROM resource_search_job WHERE resource_id = ?", resourceId);
        searchIndexMapper.enqueue(resourceId, 5);
        assertThat(searchIndexMapper.find(resourceId)).isEqualTo(new Job(resourceId, 5, null, 0, null));
        claimSearchAttempt(resourceId, OLD_ATTEMPT);
        LocalDateTime retryAt = searchRetryAt(resourceId);

        searchIndexMapper.enqueue(resourceId, 3);
        searchIndexMapper.enqueue(resourceId, 5);

        assertThat(searchIndexMapper.find(resourceId)).isEqualTo(new Job(resourceId, 5, null, 1, OLD_ATTEMPT));
        assertThat(searchRetryAt(resourceId)).isEqualTo(retryAt);

        searchIndexMapper.enqueue(resourceId, 6);

        assertThat(searchIndexMapper.find(resourceId)).isEqualTo(new Job(resourceId, 6, null, 0, null));
        assertThat(searchRetryAt(resourceId)).isBefore(retryAt);
        assertThat(searchIndexMapper.due()).contains(new Job(resourceId, 6, null, 0, null));
    }

    @Test
    void shouldRejectStaleAttemptsAndFailuresAfterSuccessfulCompletion() {
        long resourceId = 98002L;
        jdbcTemplate.update("DELETE FROM resource_search_job WHERE resource_id = ?", resourceId);
        jdbcTemplate.update("UPDATE resource_search_generation SET index_uuid = NULL WHERE id = 1");
        insertSuggestionResource(resourceId, Resource.STATUS_APPROVED, "可检索材料", "可检索课程");
        jdbcTemplate.update("UPDATE resource SET revision = 7 WHERE id = ?", resourceId);
        assertThat(searchIndexMapper.changeGeneration(null, "search-index-old")).isEqualTo(1);
        searchIndexMapper.enqueue(resourceId, 7);
        claimSearchAttempt(resourceId, OLD_ATTEMPT);

        assertThat(searchIndexMapper.changeGeneration("search-index-old", "search-index-new")).isEqualTo(1);
        assertThat(searchIndexMapper.changeGeneration("search-index-old", "search-index-stale")).isZero();
        assertThat(searchIndexMapper.generation()).isEqualTo("search-index-new");
        searchIndexMapper.requeueAll();
        assertThat(searchIndexMapper.due()).contains(new Job(resourceId, 7, null, 0, null));
        claimSearchAttempt(resourceId, CURRENT_ATTEMPT);
        searchIndexMapper.complete(resourceId, 7, "search-index-old", CURRENT_ATTEMPT);
        searchIndexMapper.complete(resourceId, 6, "search-index-new", CURRENT_ATTEMPT);
        searchIndexMapper.complete(resourceId, 7, "search-index-new", OLD_ATTEMPT);
        searchIndexMapper.recordFailure(resourceId, 7, "search-index-old", CURRENT_ATTEMPT, "OLD_INDEX");
        searchIndexMapper.recordFailure(resourceId, 7, "search-index-new", OLD_ATTEMPT, "OLD_ATTEMPT");
        assertThat(searchIndexMapper.operationJobs(resourceId, 1)).singleElement().satisfies(job -> {
            assertThat(job.state()).isEqualTo("WAITING");
            assertThat(job.failureCode()).isNull();
            assertThat(job.indexedRevision()).isNull();
            assertThat(job.retryToken()).isEqualTo(CURRENT_ATTEMPT);
        });

        searchIndexMapper.recordFailure(resourceId, 7, "search-index-new", CURRENT_ATTEMPT, "EXTRACTION_FAILED");
        assertThat(searchIndexMapper.operationJobs(resourceId, 1)).singleElement().satisfies(job -> {
            assertThat(job.state()).isEqualTo("BACKOFF");
            assertThat(job.failureCode()).isEqualTo("EXTRACTION_FAILED");
            assertThat(job.failedAt()).isNotNull();
        });
        searchIndexMapper.complete(resourceId, 7, "search-index-new", CURRENT_ATTEMPT);
        searchIndexMapper.recordFailure(resourceId, 7, "search-index-new", CURRENT_ATTEMPT, "LATE_FAILURE");
        assertThat(searchIndexMapper.find(resourceId)).isEqualTo(new Job(resourceId, 7, 7L, 1, null));
        assertThat(searchIndexMapper.operationJobs(resourceId, 1)).singleElement().satisfies(job -> {
            assertThat(job.state()).isEqualTo("INDEXED");
            assertThat(job.failureCode()).isNull();
            assertThat(job.failedAt()).isNull();
        });
        assertThat(searchRetryAt(resourceId)).isNull();
    }

    @Test
    void shouldCompleteOriginalDeliveryAfterAnAutomaticRedispatch() {
        long resourceId = 98004L;
        jdbcTemplate.update("DELETE FROM resource_search_job WHERE resource_id = ?", resourceId);
        jdbcTemplate.update("UPDATE resource_search_generation SET index_uuid = 'retry-index' WHERE id = 1");
        searchIndexMapper.enqueue(resourceId, 7);
        claimSearchAttempt(resourceId, CURRENT_ATTEMPT);
        Job originalDelivery = searchIndexMapper.find(resourceId);
        jdbcTemplate.update("""
                UPDATE resource_search_job SET next_attempt_at = CURRENT_TIMESTAMP(3) WHERE resource_id = ?
                """, resourceId);

        assertThat(searchIndexMapper.claim(originalDelivery, 3600, originalDelivery.attemptToken())).isEqualTo(1);
        assertThat(searchIndexMapper.find(resourceId)).isEqualTo(new Job(resourceId, 7, null, 2, CURRENT_ATTEMPT));
        searchIndexMapper.complete(resourceId, originalDelivery.revision(), "retry-index",
                originalDelivery.attemptToken());

        assertThat(searchIndexMapper.find(resourceId)).isEqualTo(new Job(resourceId, 7, 7L, 2, null));
        assertThat(searchRetryAt(resourceId)).isNull();
    }

    @Test
    void shouldAllowOnlyOneConcurrentAdminToUseTheSameRetryTokenAndPersistThatActor() throws Exception {
        long resourceId = 98003L;
        jdbcTemplate.update("DELETE FROM resource_search_job WHERE resource_id = ?", resourceId);
        insertSuggestionResource(resourceId, Resource.STATUS_APPROVED, "补偿材料", "补偿课程");
        searchIndexMapper.enqueue(resourceId, 0);
        claimSearchAttempt(resourceId, CURRENT_ATTEMPT);
        Job oldSnapshot = searchIndexMapper.find(resourceId);
        LocalDateTime scheduled = searchRetryAt(resourceId);
        var begin = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> {
                assertThat(begin.await(5, TimeUnit.SECONDS)).isTrue();
                return searchIndexOperations.retry(resourceId, 0, CURRENT_ATTEMPT, 100L);
            });
            Future<Boolean> second = pool.submit(() -> {
                assertThat(begin.await(5, TimeUnit.SECONDS)).isTrue();
                return searchIndexOperations.retry(resourceId, 0, CURRENT_ATTEMPT, 101L);
            });
            begin.countDown();
            boolean firstSucceeded = first.get(5, TimeUnit.SECONDS);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(!firstSucceeded);
            assertThat(searchIndexMapper.find(resourceId)).isEqualTo(
                    new Job(resourceId, oldSnapshot.revision(), null, oldSnapshot.attempts(), null));
            assertThat(searchIndexMapper.claim(oldSnapshot, 3600, CURRENT_ATTEMPT)).isZero();
            assertThat(searchIndexMapper.operationJobs(resourceId, 1)).singleElement().satisfies(job -> {
                assertThat(job.state()).isEqualTo("READY");
                assertThat(job.retryToken()).isNull();
                assertThat(job.nextAttemptAt()).isBefore(scheduled);
                assertThat(job.lastRetriedAt()).isEqualTo(job.nextAttemptAt());
                assertThat(job.lastRetriedBy()).isEqualTo(firstSucceeded ? 100L : 101L);
            });
        } finally {
            pool.shutdownNow();
        }
    }

    private void claimSearchAttempt(long resourceId, String token) {
        assertThat(searchIndexMapper.claim(searchIndexMapper.find(resourceId), 3600, token)).isEqualTo(1);
    }

    private LocalDateTime searchRetryAt(long resourceId) {
        return jdbcTemplate.queryForObject("SELECT next_attempt_at FROM resource_search_job WHERE resource_id = ?",
                LocalDateTime.class, resourceId);
    }

    @Test
    void searchSuggestionsShouldOnlyReturnApprovedTitlesAndCourses() {
        insertSuggestionResource(300L, Resource.STATUS_PENDING_REVIEW, "算法 1 待审标题", "算法 1 待审课程");
        insertSuggestionResource(301L, Resource.STATUS_REJECTED, "算法 2 拒绝标题", "算法 2 拒绝课程");
        insertSuggestionResource(302L, Resource.STATUS_OFFLINE, "算法 3 下架标题", "算法 3 下架课程");
        insertSuggestionResource(303L, Resource.STATUS_DELETED, "算法 4 删除标题", "算法 4 删除课程");
        insertSuggestionResource(304L, Resource.STATUS_APPROVED, "算法 5 公开标题", "算法 5 公开课程");

        assertThat(searchService.suggestPublicResources("算法", 10))
                .containsExactlyInAnyOrder("算法 5 公开标题", "算法 5 公开课程");
    }

    @Test
    void searchSuggestionsShouldMatchLiteralWildcardsAndSortUniqueTitleAndCourseValuesBeforeLimiting() {
        insertSuggestionResource(300L, Resource.STATUS_APPROVED, "课!%_03", "课!%_02");
        insertSuggestionResource(301L, Resource.STATUS_APPROVED, "课!%_02", "课!%_01");
        insertSuggestionResource(302L, Resource.STATUS_APPROVED, "课!AB00", "课AB00");

        assertThat(searchService.suggestPublicResources(" 课!%_ ", 10))
                .containsExactly("课!%_01", "课!%_02", "课!%_03");
        assertThat(searchService.suggestPublicResources("课!%_", 2)).containsExactly("课!%_01", "课!%_02");
    }

    @Test
    void searchSuggestionsShouldDisappearAsSoonAsApprovedResourceReturnsToReviewOrGoesOffline() {
        insertLifecycleFixture();
        mockAdmin();
        auditService.approve(100L, new AuditApproveDTO());
        assertThat(searchService.suggestPublicResources("初次", 10)).containsExactly("初次提交");

        mockStudent();
        resourceService.updateMyResource(100L, lifecycleUpdate(1L));
        assertThat(searchService.suggestPublicResources("初次", 10)).isEmpty();
        assertThat(searchService.suggestPublicResources("修订", 10)).isEmpty();

        mockAdmin();
        AuditApproveDTO approve = new AuditApproveDTO();
        approve.setRevision(2L);
        auditService.approve(100L, approve);
        assertThat(searchService.suggestPublicResources("修订", 10)).containsExactly("修订后的资料");
        ResourceOfflineDTO offline = new ResourceOfflineDTO();
        offline.setOfflineReason("公开权限变更");
        offline.setRevision(3L);
        auditService.offline(100L, offline);
        assertThat(searchService.suggestPublicResources("修订", 10)).isEmpty();
        assertThat(searchService.suggestPublicResources("计算", 10)).isEmpty();
    }

    @Test
    void listPendingReviewsShouldRequireAdminAndReturnFilteredPage() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_PENDING_REVIEW,
                "Java 待审核资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        insertResource(101L, STUDENT_USER_ID, 201L, Resource.STATUS_APPROVED,
                "Java 已通过资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 3, 10, 0));
        insertResource(102L, 10002L, 202L, Resource.STATUS_PENDING_REVIEW,
                "算法待审核资料", Resource.TYPE_NOTE, LocalDateTime.of(2026, 1, 4, 10, 0));
        mockAdmin();

        PageQuery pageQuery = new PageQuery();
        pageQuery.setPageNo(1);
        pageQuery.setPageSize(10);
        PageResult<PendingReviewResourceVO> page = auditService.listPendingReviews(
                "Java", Resource.TYPE_COURSEWARE, STUDENT_USER_ID, pageQuery);

        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.records()).hasSize(1);
        assertThat(page.records().get(0).resourceId()).isEqualTo(100L);
        assertThat(page.records().get(0).status()).isEqualTo(Resource.STATUS_PENDING_REVIEW);

        mockStudent();
        assertThatThrownBy(() -> auditService.listPendingReviews(null, null, null, pageQuery))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN.getCode());
    }

    @Test
    void auditEntriesShouldRejectStudentRoleBeforeBusinessAccess() {
        mockStudent();
        assertAllAuditCallsForbidden();
    }

    private void assertAllAuditCallsForbidden() {
        AuditRejectDTO rejectDTO = new AuditRejectDTO();
        rejectDTO.setRejectReason("内容不完整");
        ResourceOfflineDTO offlineDTO = new ResourceOfflineDTO();
        offlineDTO.setOfflineReason("版权风险");

        // 管理员边界必须在状态机和数据库访问前统一生效，避免普通用户探测资料状态。
        assertForbidden(() -> auditService.listPendingReviews(null, null, null, new PageQuery()));
        assertForbidden(() -> auditService.approve(100L, new AuditApproveDTO()));
        assertForbidden(() -> auditService.reject(100L, rejectDTO));
        assertForbidden(() -> auditService.offline(100L, offlineDTO));
        assertForbidden(() -> auditService.listAuditRecords(100L));
        assertForbidden(() -> auditService.loadReviewFile(100L, 0L));
    }

    @Test
    void authenticatedAdminShouldLoseAuditAccessAfterAccountChanges() {
        mockAdmin();
        insertLifecycleFixture();
        assertThat(auditService.listPendingReviews(null, null, null, new PageQuery()).total()).isEqualTo(1L);

        jdbcTemplate.update("UPDATE `user` SET role = ? WHERE id = ?", User.ROLE_STUDENT, ADMIN_USER_ID);
        assertAllAuditCallsForbidden();

        jdbcTemplate.update("UPDATE `user` SET role = ?, status = ? WHERE id = ?",
                User.ROLE_ADMIN, User.STATUS_DISABLED, ADMIN_USER_ID);
        assertAllAuditCallsForbidden();

        jdbcTemplate.update("DELETE FROM `user` WHERE id = ?", ADMIN_USER_ID);
        assertAllAuditCallsForbidden();

        assertThat(resourceMapper.selectById(100L).getRevision()).isZero();
        assertThat(auditRecordMapper.selectByResourceId(100L)).isEmpty();
    }

    @Test
    void approveShouldUpdateResourceAndInsertAuditRecord() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_PENDING_REVIEW,
                "Java 待通过资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        mockAdmin();
        AuditApproveDTO dto = new AuditApproveDTO();
        dto.setAuditReason("资料内容完整");

        AuditResultVO result = auditService.approve(100L, dto);

        Resource resource = resourceMapper.selectById(100L);
        List<AuditRecord> records = auditRecordMapper.selectByResourceId(100L);
        assertThat(result.resourceId()).isEqualTo(100L);
        assertThat(result.actionType()).isEqualTo(AuditRecord.ACTION_APPROVE);
        assertThat(result.beforeStatus()).isEqualTo(Resource.STATUS_PENDING_REVIEW);
        assertThat(result.afterStatus()).isEqualTo(Resource.STATUS_APPROVED);
        assertThat(result.auditRecordId()).isNotNull();
        assertThat(result.approvedAt()).isNotNull();
        assertThat(resource.getStatus()).isEqualTo(Resource.STATUS_APPROVED);
        assertThat(resource.getApprovedAt()).isNotNull();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getAuditorId()).isEqualTo(ADMIN_USER_ID);
        assertThat(records.get(0).getAuditReason()).isEqualTo("资料内容完整");
    }

    @Test
    void rejectShouldUpdateReasonAndInsertAuditRecord() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_PENDING_REVIEW,
                "Java 待拒绝资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        mockAdmin();
        AuditRejectDTO dto = new AuditRejectDTO();
        dto.setRejectReason("内容与课程无关");

        AuditResultVO result = auditService.reject(100L, dto);

        Resource resource = resourceMapper.selectById(100L);
        List<AuditRecord> records = auditRecordMapper.selectByResourceId(100L);
        assertThat(result.actionType()).isEqualTo(AuditRecord.ACTION_REJECT);
        assertThat(result.afterStatus()).isEqualTo(Resource.STATUS_REJECTED);
        assertThat(resource.getStatus()).isEqualTo(Resource.STATUS_REJECTED);
        assertThat(resource.getRejectReason()).isEqualTo("内容与课程无关");
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getBeforeStatus()).isEqualTo(Resource.STATUS_PENDING_REVIEW);
        assertThat(records.get(0).getAfterStatus()).isEqualTo(Resource.STATUS_REJECTED);
    }

    @Test
    void offlineShouldUpdateApprovedResourceAndInsertAuditRecord() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_APPROVED,
                "Java 待下架资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        mockAdmin();
        ResourceOfflineDTO dto = new ResourceOfflineDTO();
        dto.setOfflineReason("版权风险");

        AuditResultVO result = auditService.offline(100L, dto);

        Resource resource = resourceMapper.selectById(100L);
        List<AuditRecord> records = auditRecordMapper.selectByResourceId(100L);
        assertThat(result.actionType()).isEqualTo(AuditRecord.ACTION_OFFLINE);
        assertThat(result.afterStatus()).isEqualTo(Resource.STATUS_OFFLINE);
        assertThat(result.offlineAt()).isNotNull();
        assertThat(resource.getStatus()).isEqualTo(Resource.STATUS_OFFLINE);
        assertThat(resource.getOfflineReason()).isEqualTo("版权风险");
        assertThat(resource.getOfflineAt()).isNotNull();
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getActionType()).isEqualTo(AuditRecord.ACTION_OFFLINE);
    }

    @Test
    void auditActionsShouldRejectInvalidStateAndMissingReason() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_APPROVED,
                "Java 已通过资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        insertResource(101L, STUDENT_USER_ID, 201L, Resource.STATUS_PENDING_REVIEW,
                "Java 待审核资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 3, 10, 0));
        mockAdmin();
        AuditRejectDTO blankReject = new AuditRejectDTO();
        blankReject.setRejectReason(" ");

        assertThatThrownBy(() -> auditService.approve(100L, new AuditApproveDTO()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.RESOURCE_STATUS_INVALID.getCode());
        assertThatThrownBy(() -> auditService.reject(101L, blankReject))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.PARAM_ERROR.getCode());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(1) FROM audit_record", Long.class)).isZero();
    }

    @Test
    void auditActionsShouldRejectMissingResource() {
        mockAdmin();

        assertThatThrownBy(() -> auditService.approve(999L, new AuditApproveDTO()))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND.getCode());
        assertThatThrownBy(() -> auditService.listAuditRecords(999L))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND.getCode());
    }

    @Test
    void approveShouldRollbackResourceUpdateWhenAuditRecordInsertFails() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_PENDING_REVIEW,
                "Java 待回滚资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        mockAdmin();
        jdbcTemplate.execute("""
                CREATE TRIGGER reject_audit_insert BEFORE INSERT ON audit_record FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fixture audit insert rejected'
                """);

        assertThatThrownBy(() -> auditService.approve(100L, new AuditApproveDTO()))
                .isInstanceOf(DataAccessException.class)
                .hasRootCauseMessage("fixture audit insert rejected");

        Resource resource = resourceMapper.selectById(100L);
        assertThat(resource.getStatus()).isEqualTo(Resource.STATUS_PENDING_REVIEW);
        assertThat(resource.getApprovedAt()).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(1) FROM audit_record", Long.class)).isZero();
    }

    @Test
    void duplicateNotificationRevisionShouldRollbackResourceAndAuditRecordTogether() {
        insertLifecycleFixture();
        jdbcTemplate.update("""
                INSERT INTO audit_notification
                    (id, recipient_id, resource_id, resource_revision, resource_title, action_type)
                VALUES (900, ?, 100, 1, '预置冲突', 1)
                """, STUDENT_USER_ID);
        mockAdmin();

        assertThatThrownBy(() -> auditService.approve(100L, new AuditApproveDTO()))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_audit_notification_revision");

        Resource resource = resourceMapper.selectById(100L);
        assertThat(resource.getStatus()).isEqualTo(Resource.STATUS_PENDING_REVIEW);
        assertThat(resource.getRevision()).isZero();
        assertThat(resource.getApprovedAt()).isNull();
        assertThat(auditRecordMapper.selectByResourceId(100L)).isEmpty();
        assertThat(jdbcTemplate.queryForList("SELECT id FROM audit_notification", Long.class)).containsExactly(900L);
    }

    @Test
    void deliveryShouldKeepCapturedRevisionAndTitleAndBeIdempotent() {
        insertLifecycleFixture();
        mockAdmin();
        AuditRejectDTO reject = new AuditRejectDTO();
        reject.setRevision(0L);
        reject.setRejectReason("需要补充正文");
        long eventId = auditService.reject(100L, reject).auditRecordId();

        mockStudent();
        assertThat(notifications.inbox(null, 10).messages()).isEmpty();
        assertThat(resourceService.updateMyResource(100L, lifecycleUpdate(1L)).revision()).isEqualTo(2L);
        assertThat(notificationMapper.deliver(eventId)).isEqualTo(1);
        assertThat(notificationMapper.deliver(eventId)).isZero();

        assertThat(notifications.inbox(null, 10).messages()).singleElement().satisfies(message -> {
            assertThat(message.id()).isEqualTo(eventId);
            assertThat(message.resourceId()).isEqualTo(100L);
            assertThat(message.resourceRevision()).isEqualTo(1L);
            assertThat(message.resourceTitle()).isEqualTo("初次提交");
            assertThat(message.actionType()).isEqualTo(AuditRecord.ACTION_REJECT);
            assertThat(message.auditReason()).isEqualTo("需要补充正文");
            assertThat(message.readAt()).isNull();
        });
        assertThat(resourceMapper.selectById(100L).getTitle()).isEqualTo("修订后的资料");
    }

    @Test
    void inboxAndReadMarkerShouldBeIsolatedByOwner() {
        insertLifecycleFixture();
        insertResource(101L, OTHER_STUDENT_USER_ID, 201L, Resource.STATUS_PENDING_REVIEW,
                "另一位上传者的资料", Resource.TYPE_NOTE, LocalDateTime.now());
        mockAdmin();
        long ownerEvent = auditService.approve(100L, new AuditApproveDTO()).auditRecordId();
        long otherEvent = auditService.approve(101L, new AuditApproveDTO()).auditRecordId();
        assertThat(notificationMapper.deliver(ownerEvent)).isEqualTo(1);
        assertThat(notificationMapper.deliver(otherEvent)).isEqualTo(1);

        UserContextHolder.set(new LoginUser(OTHER_STUDENT_USER_ID, User.ROLE_STUDENT, "audit-other-student-jti"));
        assertThat(notifications.inbox(null, 10).messages()).extracting(Message::id).containsExactly(otherEvent);
        notifications.markRead(ownerEvent);

        mockStudent();
        assertThat(notifications.inbox(null, 10).messages()).singleElement().satisfies(message -> {
            assertThat(message.id()).isEqualTo(ownerEvent);
            assertThat(message.readAt()).isNull();
        });
        notifications.markRead(ownerEvent);
        LocalDateTime readAt = notifications.inbox(null, 10).messages().get(0).readAt();
        assertThat(readAt).isNotNull();
        notifications.markRead(ownerEvent);
        assertThat(notifications.inbox(null, 10).messages().get(0).readAt()).isEqualTo(readAt);
    }

    @Test
    void listAuditRecordsShouldReturnAuditHistory() {
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_PENDING_REVIEW,
                "Java 审核历史资料", Resource.TYPE_COURSEWARE, LocalDateTime.of(2026, 1, 2, 10, 0));
        mockAdmin();
        AuditRejectDTO dto = new AuditRejectDTO();
        dto.setRejectReason("内容不完整");
        auditService.reject(100L, dto);

        List<AuditRecordVO> records = auditService.listAuditRecords(100L);

        assertThat(records).hasSize(1);
        assertThat(records.get(0).resourceId()).isEqualTo(100L);
        assertThat(records.get(0).auditorId()).isEqualTo(ADMIN_USER_ID);
        assertThat(records.get(0).actionType()).isEqualTo(AuditRecord.ACTION_REJECT);
        assertThat(records.get(0).auditReason()).isEqualTo("内容不完整");
        assertThat(records.get(0).createdAt()).isNotNull();
    }

    @Test
    void ownerCanResubmitRejectedVersionAndDeleteAfterApproval() {
        insertLifecycleFixture();
        mockAdmin();
        AuditRejectDTO reject = new AuditRejectDTO();
        reject.setRevision(0L);
        reject.setRejectReason("需要补充正文");
        auditService.reject(100L, reject);

        UserContextHolder.set(new LoginUser(10002L, 1, "other-owner"));
        assertThatThrownBy(() -> resourceService.getMyResourceForEdit(100L))
                .isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND.getCode());
        assertThatThrownBy(() -> resourceService.deleteMyResource(100L, 1L))
                .isInstanceOf(BusinessException.class).extracting("code")
                .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND.getCode());

        mockStudent();
        assertThat(resourceService.getMyResourceForEdit(100L).status()).isEqualTo(Resource.STATUS_REJECTED);
        assertThat(resourceService.updateMyResource(100L, lifecycleUpdate(1L)).revision()).isEqualTo(2L);
        Resource resubmitted = resourceMapper.selectById(100L);
        assertThat(resubmitted.getStatus()).isEqualTo(Resource.STATUS_PENDING_REVIEW);
        assertThat(resubmitted.getRejectReason()).isNull();
        assertThat(resubmitted.getApprovedAt()).isNull();

        mockAdmin();
        assertConflict(() -> auditService.approve(100L, new AuditApproveDTO()));
        assertConflict(() -> auditService.loadReviewFile(100L, 0L));
        AuditApproveDTO approve = new AuditApproveDTO();
        approve.setRevision(2L);
        auditService.approve(100L, approve);
        assertThat(auditService.listAuditRecords(100L)).hasSize(2);
        assertThat(resourceService.getPublicDetail(100L).title()).isEqualTo("修订后的资料");
        assertThat(searchService.suggestPublicResources("修订", 10)).containsExactly("修订后的资料");
        ResourceOfflineDTO staleOffline = new ResourceOfflineDTO();
        staleOffline.setOfflineReason("旧页面决策");
        assertConflict(() -> auditService.offline(100L, staleOffline));

        mockStudent();
        resourceService.deleteMyResource(100L, 3L);
        resourceService.deleteMyResource(100L, 3L);
        assertThat(resourceMapper.selectById(100L).getStatus()).isEqualTo(Resource.STATUS_DELETED);
        assertThat(resourceMapper.selectById(100L).getRevision()).isEqualTo(4L);
        assertThat(resourceMapper.countActiveByUploaderAndFileId(STUDENT_USER_ID, 200L)).isZero();
        assertConflict(() -> resourceService.getPublicDetail(100L));
        assertThat(searchService.suggestPublicResources("修订", 10)).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM file_info", Integer.class)).isEqualTo(1);
    }

    @Test
    void concurrentEditAndApprovalCanCommitOnlyOneOperationForTheSameRevision() throws Exception {
        insertLifecycleFixture();
        var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            var edit = workers.submit(() -> applyWhenReady(start, () -> {
                mockStudent();
                resourceService.updateMyResource(100L, lifecycleUpdate(0L));
            }));
            var approve = workers.submit(() -> applyWhenReady(start, () -> {
                mockAdmin();
                auditService.approve(100L, new AuditApproveDTO());
            }));
            start.countDown();
            assertThat(List.of(edit.get(10, TimeUnit.SECONDS), approve.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            workers.shutdownNow();
        }
        Resource latest = resourceMapper.selectById(100L);
        assertThat(latest.getRevision()).isEqualTo(1L);
        if (latest.isApproved()) {
            assertThat(latest.getTitle()).isEqualTo("初次提交");
            assertThat(auditRecordMapper.selectByResourceId(100L)).hasSize(1);
        } else {
            assertThat(latest.getTitle()).isEqualTo("修订后的资料");
            assertThat(auditRecordMapper.selectByResourceId(100L)).isEmpty();
        }
    }

    @Test
    void favoriteStatusReadsEachRelationAndConcurrentRestorationCountsOnce() throws Exception {
        insertLifecycleFixture();
        mockAdmin();
        auditService.approve(100L, new AuditApproveDTO());
        insertResource(101L, STUDENT_USER_ID + 1, 200L, Resource.STATUS_APPROVED,
                "另一个资料", Resource.TYPE_NOTE, LocalDateTime.now());
        jdbcTemplate.update("INSERT INTO favorite (user_id, resource_id, status) VALUES (?, 100, 0), (?, 101, 1)",
                STUDENT_USER_ID, STUDENT_USER_ID);
        var start = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(8);
        try {
            var jobs = new ArrayList<Future<Boolean>>();
            for (int index = 0; index < 8; index++) {
                jobs.add(workers.submit(() -> applyWhenReady(start, () -> {
                    mockStudent();
                    favoriteService.favorite(100L);
                })));
            }
            start.countDown();
            for (var job : jobs) assertThat(job.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            workers.shutdownNow();
        }
        mockStudent();
        assertThat(favoriteService.getFavoriteStatus(100L).favorited()).isTrue();
        assertThat(favoriteService.getFavoriteStatus(101L).favorited()).isTrue();
        assertThat(resourceMapper.selectById(100L).getFavoriteCount()).isEqualTo(1L);
        resourceService.updateMyResource(100L, lifecycleUpdate(1L));
        assertThat(favoriteService.listMyFavorites(new PageQuery()).records())
                .filteredOn(row -> row.resourceId().equals(100L)).singleElement()
                .satisfies(row -> assertThat(row.title()).isNull());
        favoriteService.unfavorite(100L);
        assertThat(favoriteService.getFavoriteStatus(100L).favorited()).isFalse();
    }

    private boolean applyWhenReady(CountDownLatch start, Runnable action) throws InterruptedException {
        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("并发测试启动超时");
        try {
            action.run();
            return true;
        } catch (BusinessException ex) {
            assertThat(ex.getCode()).isEqualTo(ErrorCode.RESOURCE_STATUS_INVALID.getCode());
            return false;
        } finally {
            UserContextHolder.clear();
        }
    }

    private void insertLifecycleFixture() {
        jdbcTemplate.update("INSERT INTO category (id, category_name) VALUES (?, '计算机')", CATEGORY_ID);
        jdbcTemplate.update("""
                INSERT INTO file_info (id, file_md5, original_name, stored_name, file_ext, storage_path, uploader_id)
                VALUES (200, '0123456789abcdef0123456789abcdef', 'fixture.txt', 'fixture.txt', 'txt', 'fixture.txt', ?)
                """, STUDENT_USER_ID);
        jdbcTemplate.update("INSERT INTO user_file_authorization (user_id, file_id, source_type) VALUES (?, 200, 1)",
                STUDENT_USER_ID);
        insertResource(100L, STUDENT_USER_ID, 200L, Resource.STATUS_PENDING_REVIEW,
                "初次提交", Resource.TYPE_NOTE, LocalDateTime.now());
    }

    private void insertSuggestionResource(long id, int status, String title, String courseName) {
        jdbcTemplate.update("""
                INSERT INTO `resource` (id, title, category_id, course_name, file_id, uploader_id, status)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, title, CATEGORY_ID, courseName, id + 1000, STUDENT_USER_ID, status);
    }

    private ResourceUpdateDTO lifecycleUpdate(long revision) {
        ResourceUpdateDTO dto = new ResourceUpdateDTO();
        dto.setRevision(revision);
        dto.setFileId(200L);
        dto.setTitle("修订后的资料");
        dto.setCategoryId(CATEGORY_ID);
        dto.setCourseName("计算机");
        dto.setResourceType(Resource.TYPE_NOTE);
        return dto;
    }

    private void assertConflict(ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(BusinessException.class)
                .extracting("code").isEqualTo(ErrorCode.RESOURCE_STATUS_INVALID.getCode());
    }

    private void mockAdmin() {
        UserContextHolder.set(new LoginUser(ADMIN_USER_ID, 2, "audit-admin-jti"));
    }

    private void mockStudent() {
        UserContextHolder.set(new LoginUser(STUDENT_USER_ID, 1, "audit-student-jti"));
    }

    private void assertForbidden(ThrowingCallable action) {
        assertThatThrownBy(action)
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN.getCode());
    }

    private void insertResource(
            long id,
            long uploaderId,
            long fileId,
            int status,
            String title,
            int resourceType,
            LocalDateTime createdAt) {
        jdbcTemplate.update("""
                INSERT INTO `resource` (
                    id, title, description, category_id, course_name, resource_type, tags,
                    file_id, uploader_id, status, view_count, download_count, favorite_count,
                    hot_score, created_at, updated_at
                )
                VALUES (?, ?, '测试资料简介', ?, 'Java 程序设计', ?, 'Java,审核',
                        ?, ?, ?, 0, 0, 0, 0.00, ?, ?)
                """,
                id,
                title,
                CATEGORY_ID,
                resourceType,
                fileId,
                uploaderId,
                status,
                createdAt,
                createdAt);
    }
}
