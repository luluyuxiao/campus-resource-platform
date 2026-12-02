package com.john.campus.controller;

import com.john.campus.common.ApiResponse;
import com.john.campus.common.ErrorCode;
import com.john.campus.search.SearchIndexOperations;
import com.john.campus.search.SearchIndexOperations.Overview;
import com.john.campus.service.impl.AdminAuthorization;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/v1/admin/search-index/jobs")
public class AdminSearchIndexController {
    public record RetryRequest(
            @NotNull @PositiveOrZero Long revision,
            @NotNull @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
            String retryToken) {}

    private final AdminAuthorization admins;
    private final SearchIndexOperations operations;

    public AdminSearchIndexController(AdminAuthorization admins, SearchIndexOperations operations) {
        this.admins = admins;
        this.operations = operations;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<Overview>> jobs(
            @RequestParam(required = false) @Positive Long resourceId,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit) {
        admins.requireCurrentAdmin();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(operations.overview(resourceId, limit)));
    }

    @PostMapping("/{resourceId}/retry")
    public ResponseEntity<ApiResponse<Void>> retry(
            @PathVariable @Positive long resourceId, @Valid @RequestBody RetryRequest request) {
        long actor = admins.requireCurrentAdmin().userId();
        if (!operations.retry(resourceId, request.revision(), request.retryToken(), actor)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                    .body(ApiResponse.fail(ErrorCode.RESOURCE_STATUS_INVALID.getCode(), "任务状态已变化，请刷新后查看"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success());
    }
}
