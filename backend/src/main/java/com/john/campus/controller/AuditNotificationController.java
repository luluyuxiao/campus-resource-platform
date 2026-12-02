package com.john.campus.controller;

import com.john.campus.common.ApiResponse;
import com.john.campus.mapper.AuditNotificationMapper.DeadLetter;
import com.john.campus.service.impl.AdminAuthorization;
import com.john.campus.service.impl.AuditNotificationService;
import com.john.campus.service.impl.AuditNotificationService.Inbox;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1")
public class AuditNotificationController {
    private final AuditNotificationService notifications;
    private final AdminAuthorization admins;

    public AuditNotificationController(AuditNotificationService notifications, AdminAuthorization admins) {
        this.notifications = notifications;
        this.admins = admins;
    }

    @GetMapping("/users/me/notifications")
    public ResponseEntity<ApiResponse<Inbox>> inbox(
            @RequestParam(required = false) @Positive Long beforeId,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(notifications.inbox(beforeId, limit)));
    }

    @PutMapping("/users/me/notifications/{id}/read")
    public ApiResponse<Void> markRead(@PathVariable @Positive long id) {
        notifications.markRead(id);
        return ApiResponse.success();
    }

    @GetMapping("/admin/notifications/dead-letters")
    public ResponseEntity<ApiResponse<List<DeadLetter>>> deadLetters(
            @RequestParam(required = false) @Positive Long beforeId,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        admins.requireCurrentAdmin();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(notifications.deadLetters(beforeId, limit)));
    }

    @PostMapping("/admin/notifications/dead-letters/{id}/replay")
    public ApiResponse<Void> replay(@PathVariable @Positive long id) {
        notifications.replay(id, admins.requireCurrentAdmin().userId());
        return ApiResponse.success();
    }
}
