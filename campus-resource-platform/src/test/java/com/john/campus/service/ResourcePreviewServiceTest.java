package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.john.campus.common.ErrorCode;
import com.john.campus.common.LoginUser;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.FileInfoMapper;
import com.john.campus.mapper.ResourceMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;

@ExtendWith(MockitoExtension.class)
class ResourcePreviewServiceTest {

    private static final String IP = "127.0.0.1";

    @Mock private ResourceMapper resources;
    @Mock private FileInfoMapper files;
    @Mock private FileAvailabilityService availability;
    @Mock private FileStorageService storage;
    @Mock private DownloadRateLimiter limiter;
    @Mock private AuditService audit;
    @Mock private SpaceAccess spaceAccess;
    @Spy private StructuredFilePreviewService structuredPreview = new StructuredFilePreviewService();
    @Spy private ObjectMapper objectMapper = new ObjectMapper();
    @InjectMocks private ResourcePreviewService previews;

    @AfterEach
    void clearUser() {
        UserContextHolder.clear();
    }

    @Test
    void anonymousUserCannotReadFiles() {
        assertError(ErrorCode.UNAUTHORIZED, () -> previews.loadPublic(1L, 2L, IP));
        assertError(ErrorCode.UNAUTHORIZED, () -> previews.loadOwned(1L, 2L, IP));
        verifyNoInteractions(resources, files, storage);
    }

    @Test
    void pendingFileIsOnlyAvailableToOwner() throws IOException {
        arrangeResource(Resource.STATUS_PENDING_REVIEW);
        login(8L);
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> previews.loadPublic(1L, 2L, IP));
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> previews.loadOwned(1L, 2L, IP));
        verifyNoInteractions(files, availability, storage);

        login(7L);
        byte[] bytes = "待审核内容".getBytes(StandardCharsets.UTF_8);
        FileInfo file = arrangeFile("txt");
        arrangeBytes(file, bytes);
        var preview = previews.loadOwned(1L, 2L, IP);
        try (var stream = preview.inputStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(bytes);
        }
        assertThat(preview.truncated()).isFalse();
        verify(limiter).checkDownloadLimit(7L, IP);
    }

    @ParameterizedTest
    @ValueSource(ints = {Resource.STATUS_PENDING_REVIEW, Resource.STATUS_REJECTED, Resource.STATUS_OFFLINE, Resource.STATUS_DELETED})
    void publicRouteDoesNotDistinguishPrivateStateFromMissingResource(int status) {
        login(8L);
        arrangeResource(status);
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> previews.loadPublic(1L, 2L, IP));
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> previews.loadPublic(9L, 2L, IP));
        verifyNoInteractions(files, availability, storage);
    }

    @Test
    void rejectsStaleRevisionAndDeletedStateBeforeLoading() {
        Resource resource = arrangeResource(Resource.STATUS_APPROVED);
        login(7L);
        assertError(ErrorCode.RESOURCE_STATUS_INVALID, () -> previews.loadPublic(1L, 1L, IP));
        assertError(ErrorCode.RESOURCE_STATUS_INVALID, () -> previews.loadOwned(1L, 1L, IP));

        resource.setStatus(Resource.STATUS_DELETED);
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> previews.loadPublic(1L, 2L, IP));
        assertError(ErrorCode.RESOURCE_STATUS_INVALID, () -> previews.loadOwned(1L, 2L, IP));
        verifyNoInteractions(files, availability, storage);
    }

    @Test
    void approvedPdfUsesStorageAndSharedTransferLimit() throws IOException {
        arrangeResource(Resource.STATUS_APPROVED);
        login(8L);
        FileInfo file = arrangeFile("PDF");
        byte[] bytes = "%PDF-1.7".getBytes(StandardCharsets.UTF_8);
        arrangeBytes(file, bytes);

        var preview = previews.loadPublic(1L, 2L, IP);
        assertThat(preview.mediaType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(preview.contentLength()).isEqualTo(bytes.length);
        try (var stream = preview.inputStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(bytes);
        }
        verify(limiter).checkDownloadLimit(8L, IP);
        verify(availability).requireAvailable(file);
    }

    @Test
    void trimsLongTextAndClosesOriginalStream() throws IOException {
        arrangeResource(Resource.STATUS_APPROVED);
        login(8L);
        FileInfo file = arrangeFile("md");
        var stream = new ByteArrayInputStream(new byte[270_000]) {
            @Override
            public void close() {
                pos = count;
            }
        };
        when(storage.loadAsResource(file)).thenReturn(new FileStorageService.FileResource(stream, 270_000));

        var preview = previews.loadPublic(1L, 2L, IP);
        assertThat(stream.available()).isZero();
        assertThat(preview.contentLength()).isEqualTo(256 * 1024);
        assertThat(preview.truncated()).isTrue();
        try (var content = preview.inputStream()) {
            assertThat(content.readAllBytes()).hasSize(256 * 1024);
        }
    }

    @Test
    void truncatedTextEndsAtACompleteUtf8Character() throws IOException {
        arrangeResource(Resource.STATUS_APPROVED);
        login(8L);
        FileInfo file = arrangeFile("txt");
        String visible = "a".repeat(256 * 1024 - 1);
        arrangeBytes(file, (visible + "中文").getBytes(StandardCharsets.UTF_8));

        var preview = previews.loadPublic(1L, 2L, IP);
        assertThat(preview.truncated()).isTrue();
        assertThat(preview.contentLength()).isEqualTo(visible.length());
        try (var content = preview.inputStream()) {
            assertThat(new String(content.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(visible);
        }
    }

    @Test
    void unsupportedFormatDoesNotOpenStorage() {
        arrangeResource(Resource.STATUS_APPROVED);
        login(8L);
        arrangeFile("exe");
        assertError(ErrorCode.FILE_TYPE_NOT_ALLOWED, () -> previews.loadPublic(1L, 2L, IP));
        verifyNoInteractions(availability, storage);
    }

    @Test
    void ownerCanDownloadOwnPendingOriginalAndCannotUseAnotherUsersRoute() throws IOException {
        arrangeResource(Resource.STATUS_PENDING_REVIEW);
        login(8L);
        assertError(ErrorCode.RESOURCE_NOT_FOUND, () -> previews.loadOwnedOriginal(1L, 2L, IP));
        verifyNoInteractions(files, availability, storage);
        login(7L);
        assertError(ErrorCode.RESOURCE_STATUS_INVALID, () -> previews.loadOwnedOriginal(1L, 0L, IP));
        FileInfo file = arrangeFile("doc");
        file.setUploaderId(7L);
        file.setOriginalName("笔记.doc");
        byte[] body = {1, 2, 3};
        arrangeBytes(file, body);
        var original = previews.loadOwnedOriginal(1L, 2L, IP);
        assertThat(original.originalName()).isEqualTo("笔记.doc");
        try (var stream = original.inputStream()) {
            assertThat(stream.readAllBytes()).isEqualTo(body);
        }
    }

    @Test
    void reviewUsesReviewAuthorizationAndExactRevisionForTheSameStructuredPreview() throws IOException {
        byte[] body = StructuredFilePreviewServiceTest.RAR5;
        var denied = new BusinessException(ErrorCode.FORBIDDEN);
        when(audit.loadReviewFile(1L, 3L)).thenThrow(denied);
        assertError(ErrorCode.FORBIDDEN, () -> previews.loadReview(1L, 3L));
        when(audit.loadReviewFile(1L, 2L)).thenReturn(new AuditService.ReviewFileInfo(
                new ByteArrayInputStream(body), "课程资料.rar", "rar", body.length));
        var preview = previews.loadReview(1L, 2L);
        assertThat(preview.mediaType().toString()).isEqualTo("application/vnd.campushub.preview+json");
        assertThat(preview.format()).isEqualTo("rar");
        try (var content = preview.inputStream()) {
            assertThat(objectMapper.readTree(content).at("/entries/0/name").asText()).isEqualTo("课程笔记.txt");
        }
        verifyNoInteractions(resources, files, availability, storage);
    }

    @Test
    void legacyOfficeFormatProvidesAFormatSpecificFallbackWithoutReadingBinary() throws IOException {
        arrangeResource(Resource.STATUS_APPROVED);
        login(8L);
        arrangeFile("doc");
        var preview = previews.loadPublic(1L, 2L, IP);
        try (var content = preview.inputStream()) {
            assertThat(objectMapper.readTree(content).get("message").asText()).contains("旧版 Word", "DOCX");
        }
        verifyNoInteractions(availability, storage);
    }

    @Test
    void sharedRateLimitPreventsStorageRead() {
        login(8L);
        var denied = new BusinessException(ErrorCode.RATE_LIMITED);
        doThrow(denied).when(limiter).checkDownloadLimit(8L, IP);
        assertThat(assertThrows(BusinessException.class, () -> previews.loadPublic(1L, 2L, IP))).isSameAs(denied);
        verifyNoInteractions(resources, files, availability, storage);
    }

    private Resource arrangeResource(int status) {
        Resource resource = new Resource();
        resource.setId(1L);
        resource.setRevision(2);
        resource.setStatus(status);
        resource.setUploaderId(7L);
        resource.setFileId(5L);
        when(resources.selectById(1L)).thenReturn(resource);
        return resource;
    }

    private FileInfo arrangeFile(String ext) {
        FileInfo file = new FileInfo();
        file.setFileExt(ext);
        when(files.selectNormalById(5L)).thenReturn(file);
        return file;
    }

    private void arrangeBytes(FileInfo file, byte[] bytes) {
        when(storage.loadAsResource(file))
                .thenReturn(new FileStorageService.FileResource(new ByteArrayInputStream(bytes), bytes.length));
    }

    private void login(long userId) {
        UserContextHolder.set(new LoginUser(userId, 1, "preview-test"));
    }

    private void assertError(ErrorCode expected, Runnable operation) {
        assertThat(assertThrows(BusinessException.class, operation::run).getCode()).isEqualTo(expected.getCode());
    }
}
