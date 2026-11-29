package com.john.campus.controller;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.john.campus.common.JwtClaims;
import com.john.campus.common.JwtUtils;
import com.john.campus.config.WebMvcConfig;
import com.john.campus.exception.GlobalExceptionHandler;
import com.john.campus.interceptor.JwtAuthenticationInterceptor;
import com.john.campus.service.ResourcePreviewService;
import com.john.campus.service.ResourcePreviewService.PreviewFile;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ResourcePreviewController.class)
@Import({WebMvcConfig.class, JwtAuthenticationInterceptor.class, GlobalExceptionHandler.class})
class ResourcePreviewControllerTest {

    @Autowired private MockMvc mvc;
    @MockitoBean private ResourcePreviewService previews;
    @MockitoBean private JwtUtils jwt;
    @MockitoBean private StringRedisTemplate redis;

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/resources/1/preview", "/api/v1/users/me/resources/1/preview",
            "/api/v1/admin/resources/1/preview", "/api/v1/users/me/resources/1/original-file"})
    void fileRoutesRequireLogin(String path) throws Exception {
        mvc.perform(get(path).param("revision", "2")).andExpect(status().isUnauthorized());
        verifyNoInteractions(previews);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void authorizedRoutesBindVersionAndProtectBinaryResponse(boolean owner) throws Exception {
        var now = LocalDateTime.now();
        when(jwt.parseToken("preview-token")).thenReturn(new JwtClaims(7L, 1, "preview-jti", now, now.plusMinutes(5)));
        when(redis.hasKey(anyString())).thenReturn(false);
        byte[] bytes = "文件内容".getBytes(StandardCharsets.UTF_8);
        var type = new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8);
        var file = new PreviewFile(new ByteArrayInputStream(bytes), bytes.length, type, true, "txt");
        String path;
        if (owner) {
            path = "/api/v1/users/me/resources/1/preview";
            when(previews.loadOwned(eq(1L), eq(2L), anyString())).thenReturn(file);
        } else {
            path = "/api/v1/resources/1/preview";
            when(previews.loadPublic(eq(1L), eq(2L), anyString())).thenReturn(file);
        }

        mvc.perform(get(path).param("revision", "2").header(HttpHeaders.AUTHORIZATION, "Bearer preview-token"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(type))
                .andExpect(content().bytes(bytes))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, bytes.length))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL,
                        allOf(containsString("private"), containsString("no-store"))))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Security-Policy", "sandbox"))
                .andExpect(header().string("X-Preview-Format", "txt"))
                .andExpect(header().string("X-Preview-Truncated", "true"));
    }
}
