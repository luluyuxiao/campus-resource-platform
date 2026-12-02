package com.john.campus.controller;

import com.john.campus.claim.ClaimGate;
import com.john.campus.claim.ClaimService;
import com.john.campus.claim.ClaimService.Activity;
import com.john.campus.claim.ClaimService.ActivityPage;
import com.john.campus.claim.ClaimService.Ticket;
import com.john.campus.common.ApiResponse;
import com.john.campus.common.ErrorCode;
import com.john.campus.common.UserContextHolder;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.ClaimMapper.Job;
import com.john.campus.mapper.ClaimMapper.Status;
import com.john.campus.service.impl.AdminAuthorization;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ClaimController {
    public record PublishForm(
            @NotBlank @Size(max = 120) String title,
            @NotBlank @Size(max = 1000) String description,
            @NotNull @Min(1) @Max(ClaimGate.MAX_SEATS) Integer total,
            @NotNull @Positive Long startsAt, @NotNull @Positive Long endsAt) {}

    private final ObjectProvider<ClaimService> service;
    private final AdminAuthorization admins;

    public ClaimController(ObjectProvider<ClaimService> service, AdminAuthorization admins) {
        this.service = service;
        this.admins = admins;
    }

    @GetMapping("/claims/activities")
    public ApiResponse<ActivityPage> list(@RequestParam(required = false) @Positive Long beforeId) {
        return ApiResponse.success(claims().list(beforeId, UserContextHolder.getRequiredUserId()));
    }

    @PostMapping("/claims/activities/{id}/claims")
    public ResponseEntity<ApiResponse<Ticket>> submit(@PathVariable @Positive long id) {
        Ticket ticket = claims().claim(id, UserContextHolder.getRequiredUserId());
        return ResponseEntity.status(ticket.status() == Status.PENDING ? 202 : 200).body(ApiResponse.success(ticket));
    }

    @GetMapping("/claims/activities/{id}/claim")
    public ApiResponse<Ticket> status(@PathVariable @Positive long id) {
        return ApiResponse.success(claims().status(id, UserContextHolder.getRequiredUserId()));
    }

    @GetMapping("/admin/claims/activities")
    public ApiResponse<ActivityPage> adminList(@RequestParam(required = false) @Positive Long beforeId) {
        admins.requireCurrentAdmin();
        return ApiResponse.success(claims().list(beforeId, null));
    }

    @PostMapping("/admin/claims/activities")
    public ApiResponse<Activity> publish(@Valid @RequestBody PublishForm form) {
        long actor = admins.requireCurrentAdmin().userId();
        var activity = new ClaimService.NewActivity(form.title(), form.description(), form.total(), form.startsAt(), form.endsAt());
        return ApiResponse.success(claims().create(activity, actor));
    }

    @GetMapping("/admin/claims/activities/{id}/jobs")
    public ApiResponse<List<Job>> jobs(@PathVariable @Positive long id) {
        admins.requireCurrentAdmin();
        return ApiResponse.success(claims().jobs(id));
    }

    @PostMapping("/admin/claims/activities/{id}/retry")
    public ApiResponse<Integer> retry(@PathVariable @Positive long id) {
        admins.requireCurrentAdmin();
        return ApiResponse.success(claims().expedite(id));
    }

    private ClaimService claims() {
        ClaimService value = service.getIfAvailable();
        if (value == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "限量领取暂未开放");
        return value;
    }
}
