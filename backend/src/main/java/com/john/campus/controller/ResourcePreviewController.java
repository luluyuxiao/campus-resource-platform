package com.john.campus.controller;

import com.john.campus.service.ResourcePreviewService;
import com.john.campus.service.ResourcePreviewService.PreviewFile;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 各访问范围的预览入口，管理员取原件仍走审核接口。 */
@RestController
@RequestMapping("/api/v1")
public class ResourcePreviewController {

    private final ResourcePreviewService previewService;

    public ResourcePreviewController(ResourcePreviewService previewService) {
        this.previewService = previewService;
    }

    @GetMapping("/resources/{resourceId}/preview")
    public ResponseEntity<InputStreamResource> publicPreview(@PathVariable Long resourceId,
                                                              @RequestParam Long revision, HttpServletRequest request) {
        return respond(previewService.loadPublic(resourceId, revision, request.getRemoteAddr()));
    }

    @GetMapping("/users/me/resources/{resourceId}/preview")
    public ResponseEntity<InputStreamResource> ownPreview(@PathVariable Long resourceId,
                                                           @RequestParam Long revision, HttpServletRequest request) {
        return respond(previewService.loadOwned(resourceId, revision, request.getRemoteAddr()));
    }

    @GetMapping("/admin/resources/{resourceId}/preview")
    public ResponseEntity<InputStreamResource> reviewPreview(@PathVariable Long resourceId, @RequestParam Long revision) {
        return respond(previewService.loadReview(resourceId, revision));
    }

    @GetMapping("/users/me/resources/{resourceId}/original-file")
    public ResponseEntity<InputStreamResource> ownOriginal(@PathVariable Long resourceId,
                                                            @RequestParam Long revision, HttpServletRequest request) {
        var file = previewService.loadOwnedOriginal(resourceId, revision, request.getRemoteAddr());
        String name = file.originalName() == null || file.originalName().isBlank()
                ? "resource-" + resourceId : file.originalName().replace('\r', '_').replace('\n', '_');
        return privateFile()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(file.contentLength())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(name, StandardCharsets.UTF_8).build().toString())
                .body(new InputStreamResource(file.inputStream()));
    }

    private ResponseEntity<InputStreamResource> respond(PreviewFile file) {
        return privateFile()
                .contentType(file.mediaType())
                .contentLength(file.contentLength())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().build().toString())
                .header("X-Preview-Format", file.format())
                .header("X-Preview-Truncated", Boolean.toString(file.truncated()))
                .body(new InputStreamResource(file.inputStream()));
    }

    private ResponseEntity.BodyBuilder privateFile() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox");
    }
}
