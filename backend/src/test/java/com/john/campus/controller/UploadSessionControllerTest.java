package com.john.campus.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.JwtUtils;
import com.john.campus.common.RedisKeyConstants;
import com.john.campus.common.UserContextHolder;
import com.john.campus.config.WebMvcConfig;
import com.john.campus.exception.GlobalExceptionHandler;
import com.john.campus.interceptor.JwtAuthenticationInterceptor;
import com.john.campus.service.impl.UploadSessionService;
import com.john.campus.service.impl.UploadSessionService.StartRequest;
import com.john.campus.service.impl.UploadSessionService.UploadConfig;
import com.john.campus.service.impl.UploadSessionService.UploadView;
import com.john.campus.vo.FileUploadVO;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(value = UploadSessionController.class, properties = {
        "app.jwt.secret=upload-session-controller-synthetic-jwt-secret",
        "app.jwt.expiration-seconds=300"
})
@Import({WebMvcConfig.class, JwtAuthenticationInterceptor.class, JwtUtils.class, GlobalExceptionHandler.class})
class UploadSessionControllerTest {

    private static final String ROOT = "/api/v1/files/upload-sessions";
    private static final String SESSION = "0".repeat(32);
    private static final String LOGIN_SESSION = "test-upload-session";
    private static final Long OWNER = 207L;
    private static final int PART_SIZE = 5 * 1024 * 1024;
    private static final int MANIFEST_LIMIT = 16 * 1024;
    private static final String SHA256 = "b".repeat(64);
    private static final String MD5 = "c".repeat(32);
    private static final String FILE_NAME = "复习资料.pdf";
    private static final byte[] PART = {1, 2, (byte) 0xff, 4};

    @Autowired private MockMvc mvc;
    @Autowired private JwtUtils jwt;
    @MockitoBean private UploadSessionService uploads;
    @MockitoBean private StringRedisTemplate redis;
    @MockitoBean private HashOperations<String, Object, Object> authSessions;

    private String token;

    @BeforeEach
    void signAccessToken() {
        token = "Bearer " + jwt.generateToken(OWNER, 1, LOGIN_SESSION);
        when(redis.opsForHash()).thenReturn(authSessions);
        when(authSessions.get(RedisKeyConstants.authSession(LOGIN_SESSION), "userId")).thenReturn(OWNER.toString());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("uploadRoutes")
    void routesRequireAccessToken(String scenario, MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ErrorCode.UNAUTHORIZED.getCode()));
        verifyNoInteractions(uploads);
    }

    private static Stream<Arguments> uploadRoutes() {
        return Stream.of(
                Arguments.of("config", get(ROOT + "/config")),
                Arguments.of("start", post(ROOT).contentType(MediaType.APPLICATION_JSON).content("{}")),
                Arguments.of("status", get(ROOT + "/{id}", SESSION)),
                Arguments.of("part", partRequest().header("X-Part-SHA256", SHA256)),
                Arguments.of("complete", post(ROOT + "/{id}/complete", SESSION)),
                Arguments.of("cancel", delete(ROOT + "/{id}", SESSION)));
    }

    @Test
    void signedTokenWithRevokedSessionCannotEnterService() throws Exception {
        when(authSessions.get(RedisKeyConstants.authSession(LOGIN_SESSION), "userId")).thenReturn(null);

        mvc.perform(authorized(get(ROOT + "/config")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(ErrorCode.SESSION_REVOKED.getCode()));
        verifyNoInteractions(uploads);
    }

    @Test
    void configReportsCapabilityAndByteLimits() throws Exception {
        when(uploads.config()).thenReturn(new UploadConfig(true, PART_SIZE, 256L * 1024 * 1024));

        mvc.perform(authorized(get(ROOT + "/config")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.partSize").value(PART_SIZE))
                .andExpect(jsonPath("$.data.maxFileSize").value(256L * 1024 * 1024));
    }

    @Test
    void manifestAtByteLimitBindsUnicodeNameAndHashList() throws Exception {
        var expected = new StartRequest(FILE_NAME, 4L, MD5, List.of(SHA256));
        when(uploads.start(expected)).thenReturn(new UploadView(SESSION, 0, PART_SIZE, 1, List.of(), null,
                LocalDateTime.of(2026, 11, 29, 21, 0)));

        mvc.perform(authorized(post(ROOT).contentType(MediaType.APPLICATION_JSON).content(manifest(MANIFEST_LIMIT))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.sessionId").value(SESSION))
                .andExpect(jsonPath("$.data.partCount").value(1));
        verify(uploads).start(expected);
    }

    @Test
    void manifestOneByteOverLimitIsRejectedBeforeCallingService() throws Exception {
        mvc.perform(authorized(post(ROOT).contentType(MediaType.APPLICATION_JSON).content(manifest(MANIFEST_LIMIT + 1))))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value(ErrorCode.FILE_TOO_LARGE.getCode()));
        verifyNoInteractions(uploads);
    }

    @Test
    void malformedManifestReturnsParameterError() throws Exception {
        mvc.perform(authorized(post(ROOT).contentType(MediaType.APPLICATION_JSON).content("{invalid")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PARAM_ERROR.getCode()));
        verifyNoInteractions(uploads);
    }

    @Test
    void binaryPartBindsSessionIndexHashLengthAndActualBytes() throws Exception {
        doAnswer(invocation -> {
            assertThat(UserContextHolder.getRequiredUserId()).isEqualTo(OWNER);
            InputStream body = invocation.getArgument(4);
            assertThat(body.readAllBytes()).isEqualTo(PART);
            return null;
        }).when(uploads).putPart(eq(SESSION), eq(0), eq(SHA256), eq((long) PART.length), any(InputStream.class));

        mvc.perform(authorized(partRequest().header("X-Part-SHA256", SHA256)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        verify(uploads).putPart(eq(SESSION), eq(0), eq(SHA256), eq((long) PART.length), any(InputStream.class));
        assertThat(UserContextHolder.get()).isNull();
    }

    @Test
    void partWithoutDigestIsRejectedBeforeCallingService() throws Exception {
        mvc.perform(authorized(partRequest()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.PARAM_ERROR.getCode()));
        verifyNoInteractions(uploads);
    }

    @Test
    void partWithJsonMediaTypeIsRejectedBeforeCallingService() throws Exception {
        mvc.perform(authorized(put(ROOT + "/{id}/parts/0", SESSION).contentType(MediaType.APPLICATION_JSON)
                        .header("X-Part-SHA256", SHA256).content("{}")))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(ErrorCode.FILE_TYPE_NOT_ALLOWED.getCode()));
        verifyNoInteractions(uploads);
    }

    @Test
    void statusReportsUploadedPartIndexes() throws Exception {
        when(uploads.status(SESSION)).thenReturn(new UploadView(SESSION, 0, PART_SIZE, 3, List.of(0, 2), null,
                LocalDateTime.of(2026, 11, 29, 21, 0)));

        mvc.perform(authorized(get(ROOT + "/{id}", SESSION)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(SESSION))
                .andExpect(jsonPath("$.data.uploadedParts[0]").value(0))
                .andExpect(jsonPath("$.data.uploadedParts[1]").value(2));
    }

    @Test
    void completionReturnsFileAndCancelBindsSession() throws Exception {
        when(uploads.complete(SESSION)).thenReturn(new FileUploadVO(17L, MD5, FILE_NAME, 4L, "pdf", true));

        mvc.perform(authorized(post(ROOT + "/{id}/complete", SESSION)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.fileId").value(17))
                .andExpect(jsonPath("$.data.secondUpload").value(true));

        mvc.perform(authorized(delete(ROOT + "/{id}", SESSION)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        verify(uploads).cancel(SESSION);
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION, token);
    }

    private static MockHttpServletRequestBuilder partRequest() {
        return put(ROOT + "/{id}/parts/{number}", SESSION, 0)
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(PART);
    }

    private static byte[] manifest(int size) {
        String json = """
                {"fileName":"%s","fileSize":4,"fileMd5":"%s","partSha256":["%s"]}
                """.formatted(FILE_NAME, MD5, SHA256);
        return (json + " ".repeat(size - json.getBytes(StandardCharsets.UTF_8).length))
                .getBytes(StandardCharsets.UTF_8);
    }
}
