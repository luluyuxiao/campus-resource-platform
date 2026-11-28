package com.john.campus.controller;

import com.john.campus.service.ResourcePreviewService;
import com.john.campus.service.ResourcePreviewService.PreviewFile;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 登录后的普通预览入口，管理员取原件仍走审核接口。 */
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

    private ResponseEntity<InputStreamResource> respond(PreviewFile file) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .contentType(file.mediaType())
                .contentLength(file.contentLength())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox")
                .header("X-Preview-Truncated", Boolean.toString(file.truncated()))
                .body(new InputStreamResource(file.inputStream()));
    }
}
