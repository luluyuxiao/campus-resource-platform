package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.john.campus.common.ErrorCode;
import com.john.campus.common.JwtClaims;
import com.john.campus.common.JwtUtils;
import com.john.campus.common.LoginUser;
import com.john.campus.common.UserContextHolder;
import com.john.campus.config.MyBatisConfig;
import com.john.campus.controller.DownloadController;
import com.john.campus.controller.FavoriteController;
import com.john.campus.controller.ResourcePreviewController;
import com.john.campus.controller.SpaceController;
import com.john.campus.dto.ResourceCreateDTO;
import com.john.campus.dto.ResourceUpdateDTO;
import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.entity.User;
import com.john.campus.enums.ResourceVisibility;
import com.john.campus.exception.BusinessException;
import com.john.campus.exception.GlobalExceptionHandler;
import com.john.campus.interceptor.JwtAuthenticationInterceptor;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.ResourceMapper;
import com.john.campus.service.impl.DownloadServiceImpl;
import com.john.campus.service.impl.FavoriteServiceImpl;
import com.john.campus.service.impl.ResourceServiceImpl;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.boot.test.autoconfigure.MybatisTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@MybatisTest
@Import({MyBatisConfig.class, ResourceServiceImpl.class, SpaceService.class, SpaceAccess.class, SpaceController.class,
        DownloadController.class, ResourcePreviewController.class, FavoriteController.class, DownloadServiceImpl.class,
        FavoriteServiceImpl.class, ResourcePreviewService.class, StructuredFilePreviewService.class,
        SpaceDatabaseIntegrationTest.JsonFixture.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
        "spring.datasource.url=${MYSQL_SPACE_TEST_URL:jdbc:mysql://localhost:3306/campushub_isolated_space_test?useSSL=false&allowPublicKeyRetrieval=true&createDatabaseIfNotExist=true}",
        "spring.datasource.username=${MYSQL_TEST_USERNAME:${MYSQL_USERNAME:root}}",
        "spring.datasource.password=${MYSQL_TEST_PASSWORD:${MYSQL_PASSWORD:}}",
        "mybatis.mapper-locations=classpath*:mapper/**/*.xml",
        "mybatis.type-aliases-package=com.john.campus.entity",
        "mybatis.configuration.map-underscore-to-camel-case=true"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql({"/sql/resource-db-test-schema.sql", "/sql/audit-account-test-schema.sql", "/sql/resource-space-test-schema.sql"})
class SpaceDatabaseIntegrationTest {
    private static final String SPACES = "/api/v1/spaces";
    private static final String TEAMS = SPACES + "/teams";
    private static final String FILES = SPACES + "/resources";
    private static final long OWNER = 10001L;
    private static final long INVITEE = 10002L;
    private static final long OUTSIDER = 10003L;
    private static final long GLOBAL_ADMIN = 90001L;
    private static final long CATEGORY = 11L;

    @Autowired
    private SpaceController controller;

    @Autowired
    private DownloadController downloadController;

    @Autowired
    private FavoriteController favoriteController;

    @Autowired
    private ResourcePreviewController previewController;

    @Autowired
    private ResourceService resources;

    @Autowired
    private ResourceMapper mapper;

    @Autowired
    private FileInfoMapper files;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper jsonMapper;

    @MockitoBean
    private AuditService audits;
    @MockitoBean
    private FileAvailabilityService fileAvailability;
    @MockitoBean
    private FileStorageService fileStorage;
    @MockitoBean
    private DownloadRateLimiter limiter;
    @MockitoBean
    private RankingService ranking;
    @MockitoBean
    private StringRedisTemplate redis;

    private MockMvc mvc;

    @TestConfiguration(proxyBeanMethods = false)
    static class JsonFixture {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @BeforeAll
    static void verifyIsolatedSchema(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class))
                .matches("campushub_[a-z0-9_]+_space_test");
    }

    @BeforeEach
    void setUp() {
        jdbc.update("UPDATE `user` SET username = 'owner' WHERE id = ?", OWNER);
        jdbc.update("UPDATE `user` SET username = 'invitee' WHERE id = ?", INVITEE);
        jdbc.update("INSERT INTO `user` (id, username, role, status) VALUES (?, 'outsider', ?, ?)",
                OUTSIDER, User.ROLE_STUDENT, User.STATUS_NORMAL);
        jdbc.update("INSERT INTO category (id, category_name) VALUES (?, '空间测试')", CATEGORY);

        JwtUtils jwt = mock(JwtUtils.class);
        when(redis.hasKey(anyString())).thenReturn(false);
        when(jwt.parseToken(anyString())).thenAnswer(invocation -> {
            String token = invocation.getArgument(0);
            long userId = Long.parseLong(token);
            LocalDateTime now = LocalDateTime.now();
            return new JwtClaims(userId, userId == GLOBAL_ADMIN ? User.ROLE_ADMIN : User.ROLE_STUDENT,
                    "old-access-" + userId, now.minusMinutes(1), now.plusHours(1));
        });
        mvc = MockMvcBuilders.standaloneSetup(controller, previewController, downloadController, favoriteController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new JwtAuthenticationInterceptor(jwt, redis))
                .build();
    }

    @AfterEach
    void clearContext() {
        UserContextHolder.clear();
    }

    @Test
    void spaceEndpointsShouldRejectNegativeTeamIdsAsInvalidParameters() throws Exception {
        request(OWNER, get(teamPath(-1))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        request(OWNER, get(FILES).param("teamId", "-1")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void spaceResourceSearchShouldRejectOverlongKeywordsAsInvalidParameters() throws Exception {
        request(OWNER, get(FILES).param("keyword", "课".repeat(101))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void shouldRequireActiveMembershipForTeamResourcesAndRecheckTheSameJwtAfterLeaving() throws Exception {
        long team = createTeam("资源研究组");
        long teamResource = createResource("隔离团队资料", ResourceVisibility.TEAM, team, 21L);
        assertThat(mapper.selectById(teamResource).getStatus()).isEqualTo(Resource.STATUS_APPROVED);
        mvc.perform(get(resourcePath(teamResource))).andExpect(status().isUnauthorized());
        request(OUTSIDER, get(resourcePath(teamResource))).andExpect(status().isNotFound());
        request(GLOBAL_ADMIN, get(resourcePath(teamResource))).andExpect(status().isNotFound());
        invite(team, "invitee", OWNER);
        request(INVITEE, get(SPACES)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.invitations[0].id").value(team))
                .andExpect(jsonPath("$.data.teams").isEmpty());
        request(INVITEE, get(resourcePath(teamResource))).andExpect(status().isNotFound());
        request(INVITEE, get(FILES).param("teamId", Long.toString(team))).andExpect(status().isNotFound());
        request(INVITEE, post(teamPath(team) + "/join")).andExpect(status().is2xxSuccessful());
        request(INVITEE, get(resourcePath(teamResource))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("隔离团队资料"));
        request(INVITEE, get(FILES).param("teamId", Long.toString(team)).param("keyword", "隔离"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        request(INVITEE, get(FILES).param("teamId", Long.toString(team)).param("keyword", "无匹配词"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        jdbc.update("UPDATE `user` SET status = ? WHERE id = ?", User.STATUS_DISABLED, INVITEE);
        request(INVITEE, get(SPACES)).andExpect(status().isForbidden());
        request(INVITEE, get(resourcePath(teamResource))).andExpect(status().isNotFound());
        jdbc.update("UPDATE `user` SET status = ? WHERE id = ?", User.STATUS_NORMAL, INVITEE);

        request(INVITEE, delete(teamPath(team) + "/membership")).andExpect(status().is2xxSuccessful());

        request(INVITEE, get(resourcePath(teamResource))).andExpect(status().isNotFound());
        request(INVITEE, get(FILES).param("teamId", Long.toString(team))).andExpect(status().isNotFound());
        request(OWNER, get(resourcePath(teamResource))).andExpect(status().isOk());
    }

    @Test
    @SuppressWarnings("unchecked")
    void previousMemberShouldLosePreviewDownloadTicketAndFavoritesAfterLeavingTheTeam() throws Exception {
        long team = createTeam("附件共享组");
        long resource = createResource("组内秘密说明", ResourceVisibility.TEAM, team, 21L);
        String resourcePath = "/api/v1/resources/" + resource;
        String preview = resourcePath + "/preview";
        invite(team, "invitee", OWNER);
        request(INVITEE, post(teamPath(team) + "/join")).andExpect(status().isOk());
        byte[] document = "团队资料文件正文".getBytes(StandardCharsets.UTF_8);
        when(fileStorage.loadAsResource(any(FileInfo.class))).thenAnswer(ignored ->
                new FileStorageService.FileResource(new ByteArrayInputStream(document), document.length));
        ValueOperations<String, String> tickets = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(tickets);
        when(tickets.setIfAbsent(anyString(), eq("revision:0"), any(Duration.class))).thenReturn(true);

        request(INVITEE, get(preview).param("revision", "0")).andExpect(status().isOk())
                .andExpect(content().bytes(document))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        request(INVITEE, post(resourcePath + "/favorites")).andExpect(status().isOk());
        request(INVITEE, delete(resourcePath + "/favorites")).andExpect(status().isOk());
        request(INVITEE, post(resourcePath + "/favorites")).andExpect(status().isOk());
        request(INVITEE, get("/api/v1/users/me/favorites")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        request(INVITEE, get(resourcePath + "/favorite-status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.favorited").value(true));
        var response = request(INVITEE, post(resourcePath + "/download-records").param("revision", "0"))
                .andExpect(status().isOk()).andReturn().getResponse();
        var ticket = jsonMapper.readTree(response.getContentAsByteArray()).path("data");
        String downloadUrl = ticket.path("downloadUrl").asText();
        String downloadTicket = ticket.path("downloadTicket").asText();
        assertThat(downloadTicket).hasSize(43);
        request(INVITEE, get("/api/v1/users/me/download-records")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].title").value("组内秘密说明"));

        request(INVITEE, delete(teamPath(team) + "/membership")).andExpect(status().isOk());

        request(INVITEE, get(preview).param("revision", "0")).andExpect(status().isNotFound());
        request(INVITEE, get(downloadUrl).header(DownloadController.DOWNLOAD_TICKET_HEADER, downloadTicket))
                .andExpect(status().isNotFound());
        request(INVITEE, get("/api/v1/users/me/favorites")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records").isEmpty());
        request(INVITEE, get(resourcePath + "/favorite-status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.favorited").value(false));
        request(INVITEE, get("/api/v1/resources/999999/favorite-status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.favorited").value(false));
        request(INVITEE, get("/api/v1/users/me/download-records")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].title").doesNotExist());
        verifyNoInteractions(ranking);
    }

    @Test
    void shouldTransferOwnershipAndKeepOneOwnerWhenRolesChangeOrMembersAreRemoved() throws Exception {
        long team = createTeam("团队权限组");
        invite(team, "invitee", OWNER);
        request(INVITEE, post(teamPath(team) + "/join")).andExpect(status().is2xxSuccessful());
        invite(team, "outsider", OWNER);
        request(OUTSIDER, post(teamPath(team) + "/join")).andExpect(status().is2xxSuccessful());
        request(OWNER, delete(teamPath(team) + "/membership")).andExpect(status().isBadRequest());
        request(INVITEE, json(put(memberPath(team, OUTSIDER) + "/role"), """
                {"role":"ADMIN"}
                """)).andExpect(status().isForbidden());

        request(OWNER, json(put(memberPath(team, INVITEE) + "/role"), """
                {"role":"OWNER"}
                """)).andExpect(status().is2xxSuccessful());
        assertThat(jdbc.queryForList("SELECT user_id FROM team_space_member WHERE team_id = ? AND role = 'OWNER'",
                Long.class, team)).containsExactly(INVITEE);
        assertThat(jdbc.queryForObject("SELECT role FROM team_space_member WHERE team_id = ? AND user_id = ?",
                String.class, team, OWNER)).isEqualTo("ADMIN");

        request(INVITEE, delete(teamPath(team) + "/membership")).andExpect(status().isBadRequest());
        request(OWNER, json(put(memberPath(team, OUTSIDER) + "/role"), """
                {"role":"OWNER"}
                """)).andExpect(status().isForbidden());
        request(INVITEE, delete(memberPath(team, OUTSIDER))).andExpect(status().is2xxSuccessful());
        request(OUTSIDER, get(teamPath(team))).andExpect(status().isNotFound());
        request(OWNER, delete(teamPath(team) + "/membership")).andExpect(status().is2xxSuccessful());
        request(INVITEE, get(teamPath(team))).andExpect(status().isOk());
    }

    @Test
    void privateAndTeamResourcesShouldStayOutOfPublicSqlWhileApprovedPublicResourcesRemainAvailable()
            throws Exception {
        long team = createTeam("发布范围");
        long privateResource = createResource("隔离个人资料", ResourceVisibility.PRIVATE, null, 21L);
        long teamResource = createResource("隔离团队资料", ResourceVisibility.TEAM, team, 22L);
        long publicResource = createResource("隔离公开资料", null, null, 23L);
        assertThat(mapper.selectById(privateResource).getStatus()).isEqualTo(Resource.STATUS_APPROVED);
        assertThat(mapper.selectById(publicResource).getStatus()).isEqualTo(Resource.STATUS_PENDING_REVIEW);
        assertThat(mapper.approvePendingReview(publicResource, LocalDateTime.now(), 0L)).isEqualTo(1);
        assertThat(mapper.selectPublicDetailById(privateResource)).isNull();
        assertThat(mapper.selectPublicDetailById(teamResource)).isNull();
        assertThat(mapper.selectPublicDetailById(publicResource)).isNotNull();
        assertThat(mapper.countApprovedResources("隔离", null, null, null, null)).isEqualTo(1);
        assertThat(mapper.searchApprovedResources("隔离", null, null, null, null, "createdAt", "desc", 0, 10))
                .extracting(Resource::getId).containsExactly(publicResource);
        assertThat(mapper.selectPublicSearchSuggestions("隔离%", 10)).containsExactly("隔离公开资料");
        assertThat(mapper.selectApprovedRankingCandidatesByIds(
                List.of(privateResource, teamResource, publicResource), null))
                .extracting(Resource::getId).containsExactly(publicResource);
        assertThat(mapper.selectApprovedResourcesAfterId(0L, 10)).extracting(Resource::getId)
                .containsExactly(publicResource);
        assertThat(mapper.selectHotApprovedResources(null, 10)).extracting(Resource::getId)
                .containsExactly(publicResource);
        request(OWNER, get(FILES)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        request(INVITEE, get(FILES)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        request(INVITEE, get(resourcePath(privateResource))).andExpect(status().isNotFound());
    }

    @Test
    void resourceOwnerShouldBeAbleToEditMetadataButCannotChangeTheOriginalVisibility() {
        seedAuthorizedFile(21L);
        long resourceId = createResourceFromAuthorizedFile("原始私有名称", ResourceVisibility.PRIVATE, null, 21L,
                "C:\\local\\附件说明.txt");
        assertThat(mapper.selectById(resourceId).getDownloadName()).isEqualTo("附件说明.txt");
        UserContextHolder.set(new LoginUser(OWNER, User.ROLE_STUDENT, "old-access-" + OWNER));
        ResourceUpdateDTO update = new ResourceUpdateDTO();
        fillResourceFields(update, "修订私有名称", ResourceVisibility.PUBLIC, null, 21L);
        update.setRevision(0L);

        assertThatThrownBy(() -> resources.updateMyResource(resourceId, update))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo(ErrorCode.PARAM_ERROR.getCode());
        assertThat(mapper.selectById(resourceId).getTitle()).isEqualTo("原始私有名称");
        update.setVisibility(null);
        resources.updateMyResource(resourceId, update);

        Resource updated = mapper.selectById(resourceId);
        assertThat(updated.getTitle()).isEqualTo("修订私有名称");
        assertThat(updated.getVisibility()).isEqualTo(ResourceVisibility.PRIVATE);
        assertThat(updated.getDownloadName()).isEqualTo("附件说明.txt");
        assertThat(updated.getStatus()).isEqualTo(Resource.STATUS_APPROVED);
        assertThat(updated.getRevision()).isEqualTo(1);
        assertThat(mapper.selectPublicDetailById(resourceId)).isNull();
    }

    @Test
    void newPublicResourcesShouldNotReuseCanonicalFileNamesFromThePrivateScope() {
        long fileId = 21L;
        createResource("个人文档", ResourceVisibility.PRIVATE, null, fileId);
        jdbc.update("UPDATE file_info SET original_name = 'private-canonical.txt' WHERE id = ?", fileId);
        long publicResourceId = createResourceFromAuthorizedFile("公开资料", ResourceVisibility.PUBLIC, null, fileId,
                null);
        FileInfo sharedFile = files.selectNormalById(fileId);
        Resource publicResource = mapper.selectById(publicResourceId);

        assertThat(sharedFile.getOriginalName()).isEqualTo("private-canonical.txt");
        assertThat(publicResource.getDownloadName()).isEmpty();
        assertThat(ResourceFileNames.downloadName(publicResource, sharedFile)).isEqualTo("resource-" + publicResourceId + ".txt");
    }

    @ParameterizedTest
    @CsvSource({"client-export.html, false", "mixed-case.TxT, true"})
    void originalDownloadShouldOnlyPreserveNamesWithTheActualFileExtension(String requestedName, boolean compatible)
            throws Exception {
        seedAuthorizedFile(21L);
        long resourceId = createResourceFromAuthorizedFile("附件命名", ResourceVisibility.PRIVATE, null, 21L,
                requestedName);
        byte[] document = "真实文本文件".getBytes(StandardCharsets.UTF_8);
        when(fileStorage.loadAsResource(any(FileInfo.class))).thenReturn(
                new FileStorageService.FileResource(new ByteArrayInputStream(document), document.length));

        var response = request(OWNER, get("/api/v1/users/me/resources/" + resourceId + "/original-file")
                .param("revision", "0"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(document))
                .andReturn().getResponse();

        String expectedName = compatible ? requestedName : "resource-" + resourceId + ".txt";
        assertThat(ContentDisposition.parse(response.getHeader(HttpHeaders.CONTENT_DISPOSITION)).getFilename())
                .isEqualTo(expectedName);
    }

    @Test
    void concurrentAcceptsShouldCreateOnlyOneMembership() throws Exception {
        long team = createTeam("并发邀请组");
        invite(team, "invitee", OWNER);
        var begin = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> joinAfter(begin, team));
            var second = pool.submit(() -> joinAfter(begin, team));
            begin.countDown();
            assertThat(List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)))
                    .allMatch(code -> code >= 200 && code < 300);
            assertThat(jdbc.queryForList("""
                    SELECT role FROM team_space_member WHERE team_id = ? AND user_id = ? AND accepted = TRUE
                    """, String.class, team, INVITEE)).containsExactly("MEMBER");
            request(INVITEE, get(teamPath(team))).andExpect(status().isOk());
        } finally {
            pool.shutdownNow();
        }
    }

    private int joinAfter(CountDownLatch begin, long team) throws Exception {
        assertThat(begin.await(5, TimeUnit.SECONDS)).isTrue();
        return request(INVITEE, post(teamPath(team) + "/join")).andReturn().getResponse().getStatus();
    }

    private long createTeam(String name) throws Exception {
        request(OWNER, json(post(TEAMS), "{\"name\":\"" + name + "\"}")).andExpect(status().is2xxSuccessful());
        return jdbc.queryForObject("SELECT id FROM team_space WHERE name = ?", Long.class, name);
    }

    private void invite(long team, String username, long actor) throws Exception {
        request(actor, json(post(teamPath(team) + "/invitations"), "{\"username\":\"" + username + "\"}"))
                .andExpect(status().is2xxSuccessful());
    }

    private long createResource(String title, ResourceVisibility visibility, Long teamId, long fileId) {
        seedAuthorizedFile(fileId);
        return createResourceFromAuthorizedFile(title, visibility, teamId, fileId, null);
    }

    private void seedAuthorizedFile(long fileId) {
        jdbc.update("""
                INSERT INTO file_info (id, file_md5, original_name, stored_name, file_ext, storage_path, uploader_id)
                VALUES (?, LPAD(?, 32, '0'), 'fixture.txt', 'fixture.txt', 'txt', 'fixture.txt', ?)
                """, fileId, fileId, OWNER);
        jdbc.update("INSERT INTO user_file_authorization (user_id, file_id, source_type) VALUES (?, ?, 1)",
                OWNER, fileId);
    }

    private long createResourceFromAuthorizedFile(String title, ResourceVisibility visibility, Long teamId, long fileId,
                                                  String fileName) {
        ResourceCreateDTO dto = new ResourceCreateDTO();
        fillResourceFields(dto, title, visibility, teamId, fileId);
        dto.setFileName(fileName);
        UserContextHolder.set(new LoginUser(OWNER, User.ROLE_STUDENT, "old-access-" + OWNER));
        try {
            return resources.create(dto).resourceId();
        } finally {
            UserContextHolder.clear();
        }
    }

    private static void fillResourceFields(ResourceCreateDTO dto, String title, ResourceVisibility visibility,
                                           Long teamId, long fileId) {
        dto.setTitle(title);
        dto.setVisibility(visibility);
        dto.setTeamId(teamId);
        dto.setCategoryId(CATEGORY);
        dto.setCourseName("空间资源课程");
        dto.setResourceType(Resource.TYPE_COURSEWARE);
        dto.setFileId(fileId);
    }

    private static String teamPath(long team) {
        return TEAMS + "/" + team;
    }

    private static String memberPath(long team, long member) {
        return teamPath(team) + "/members/" + member;
    }

    private static String resourcePath(long resource) {
        return FILES + "/" + resource;
    }

    private ResultActions request(long actor, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + actor));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
}
