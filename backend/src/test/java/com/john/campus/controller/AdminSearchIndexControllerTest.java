package com.john.campus.controller;

import static com.john.campus.interceptor.JwtAuthenticationInterceptor.AUTHORIZATION_HEADER;
import static com.john.campus.interceptor.JwtAuthenticationInterceptor.BEARER_PREFIX;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.JwtClaims;
import com.john.campus.common.JwtUtils;
import com.john.campus.config.WebMvcConfig;
import com.john.campus.entity.User;
import com.john.campus.exception.GlobalExceptionHandler;
import com.john.campus.interceptor.JwtAuthenticationInterceptor;
import com.john.campus.mapper.UserMapper;
import com.john.campus.search.SearchIndexOperations;
import com.john.campus.service.impl.AdminAuthorization;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(AdminSearchIndexController.class)
@Import({WebMvcConfig.class, JwtAuthenticationInterceptor.class, GlobalExceptionHandler.class, AdminAuthorization.class})
class AdminSearchIndexControllerTest {
    private static final String JOBS = "/api/v1/admin/search-index/jobs";
    private static final String RETRY_TOKEN = "00000000-0000-0000-0000-000000000002";
    private static final long ADMIN_ID = 90L;

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private SearchIndexOperations operations;
    @MockitoBean
    private UserMapper users;
    @MockitoBean
    private JwtUtils jwt;
    @MockitoBean
    private StringRedisTemplate redis;

    @BeforeEach
    void setUpAuthentication() {
        when(jwt.parseToken("student")).thenReturn(claims(10L, User.ROLE_STUDENT, "student-jti"));
        when(jwt.parseToken("admin")).thenReturn(claims(ADMIN_ID, User.ROLE_ADMIN, "admin-jti"));
        when(redis.hasKey(anyString())).thenReturn(false);
    }

    @Test
    void jobsAndRetryShouldRejectStudentsAndPreviouslyPrivilegedAdmins() throws Exception {
        mvc.perform(get(JOBS)).andExpect(status().isUnauthorized());
        mvc.perform(get(JOBS).header(AUTHORIZATION_HEADER, BEARER_PREFIX + "student"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN.getCode()));
        mvc.perform(retry().header(AUTHORIZATION_HEADER, BEARER_PREFIX + "admin"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(operations);
    }

    @Test
    void adminRetryShouldReturnConflictAfterOneSuccessfulUseAndProhibitCaching() throws Exception {
        when(users.existsWithRoleAndStatus(ADMIN_ID, User.ROLE_ADMIN, User.STATUS_NORMAL)).thenReturn(true);
        when(operations.retry(13L, 6L, RETRY_TOKEN, ADMIN_ID)).thenReturn(true, false);

        mvc.perform(retry().header(AUTHORIZATION_HEADER, BEARER_PREFIX + "admin"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL,
                        allOf(containsString("private"), containsString("no-store"))));
        mvc.perform(retry().header(AUTHORIZATION_HEADER, BEARER_PREFIX + "admin"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(ErrorCode.RESOURCE_STATUS_INVALID.getCode()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL,
                        allOf(containsString("private"), containsString("no-store"))));
    }

    private static MockHttpServletRequestBuilder retry() {
        return post(JOBS + "/13/retry")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"revision":6,"retryToken":"%s"}
                        """.formatted(RETRY_TOKEN));
    }

    private static JwtClaims claims(long userId, int role, String jti) {
        LocalDateTime now = LocalDateTime.now();
        return new JwtClaims(userId, role, jti, now.minusMinutes(1), now.plusHours(1));
    }
}
