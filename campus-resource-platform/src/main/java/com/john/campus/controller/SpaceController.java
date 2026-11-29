package com.john.campus.controller;

import com.john.campus.common.ApiResponse;
import com.john.campus.common.PageResult;
import com.john.campus.dto.PageQuery;
import com.john.campus.enums.SpaceRole;
import com.john.campus.mapper.SpaceMapper.TeamSummary;
import com.john.campus.service.ResourceService;
import com.john.campus.service.SpaceService;
import com.john.campus.vo.MyResourceVO;
import com.john.campus.vo.ResourceDetailVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/spaces")
public class SpaceController {
    public record TeamName(@NotBlank @Size(max = 100) String name) {}
    public record Invitee(@NotBlank @Size(max = 50) String username) {}
    public record RoleChange(@NotNull SpaceRole role) {}

    private final SpaceService spaces;
    private final ResourceService resources;

    public SpaceController(SpaceService spaces, ResourceService resources) {
        this.spaces = spaces;
        this.resources = resources;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<SpaceService.Overview>> overview() {
        return privateResponse(spaces.overview());
    }

    @PostMapping("/teams")
    public ResponseEntity<ApiResponse<TeamSummary>> create(@Valid @RequestBody TeamName body) {
        return privateResponse(spaces.create(body.name()));
    }

    @GetMapping("/teams/{teamId}")
    public ResponseEntity<ApiResponse<SpaceService.TeamDetail>> team(@PathVariable @Positive long teamId) {
        return privateResponse(spaces.team(teamId));
    }

    @PostMapping("/teams/{teamId}/invitations")
    public ResponseEntity<ApiResponse<Void>> invite(@PathVariable @Positive long teamId, @Valid @RequestBody Invitee body) {
        spaces.invite(teamId, body.username());
        return privateResponse(null);
    }

    @PostMapping("/teams/{teamId}/join")
    public ResponseEntity<ApiResponse<Void>> join(@PathVariable @Positive long teamId) {
        spaces.join(teamId);
        return privateResponse(null);
    }

    @DeleteMapping("/teams/{teamId}/membership")
    public ResponseEntity<ApiResponse<Void>> leave(@PathVariable @Positive long teamId) {
        spaces.leave(teamId);
        return privateResponse(null);
    }

    @PutMapping("/teams/{teamId}/members/{userId}/role")
    public ResponseEntity<ApiResponse<Void>> changeRole(@PathVariable @Positive long teamId,
                                                          @PathVariable @Positive long userId,
                                                          @Valid @RequestBody RoleChange body) {
        spaces.changeRole(teamId, userId, body.role());
        return privateResponse(null);
    }

    @DeleteMapping("/teams/{teamId}/members/{userId}")
    public ResponseEntity<ApiResponse<Void>> remove(@PathVariable @Positive long teamId,
                                                      @PathVariable @Positive long userId) {
        spaces.remove(teamId, userId);
        return privateResponse(null);
    }

    @GetMapping("/resources")
    public ResponseEntity<ApiResponse<PageResult<MyResourceVO>>> list(@RequestParam(required = false) @Positive Long teamId,
            @RequestParam(required = false) @Size(max = 100) String keyword, @Valid PageQuery page) {
        return privateResponse(resources.listSpaceResources(teamId, keyword, page));
    }

    @GetMapping("/resources/{resourceId}")
    public ResponseEntity<ApiResponse<ResourceDetailVO>> detail(@PathVariable @Positive long resourceId) {
        return privateResponse(resources.getSpaceDetail(resourceId));
    }

    private <T> ResponseEntity<ApiResponse<T>> privateResponse(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(ApiResponse.success(result));
    }
}
