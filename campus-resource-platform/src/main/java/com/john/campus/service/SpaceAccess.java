package com.john.campus.service;

import com.john.campus.common.ErrorCode;
import com.john.campus.entity.Resource;
import com.john.campus.enums.SpaceRole;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.SpaceMapper;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class SpaceAccess {
    private final SpaceMapper mapper;

    public SpaceAccess(SpaceMapper mapper) {
        this.mapper = mapper;
    }

    public void requireEnabled(long userId) {
        if (!mapper.isEnabled(userId)) throw new BusinessException(ErrorCode.FORBIDDEN, "当前账号不可用");
    }

    public SpaceRole requireMember(long teamId, long userId) {
        SpaceRole role = mapper.selectActiveRole(teamId, userId);
        if (role == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "团队不存在");
        return role;
    }

    public void requireResourceScope(Resource resource, long userId) {
        if (!canReadResourceScope(resource, userId)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "资料不存在");
        }
    }

    public boolean canReadResourceScope(Resource resource, long userId) {
        return switch (resource.getVisibility()) {
            case PUBLIC -> true;
            case PRIVATE -> Objects.equals(resource.getUploaderId(), userId) && mapper.isEnabled(userId);
            case TEAM -> mapper.selectActiveRole(resource.getTeamId(), userId) != null;
        };
    }

    public void lockTeam(long teamId) {
        if (mapper.lockTeam(teamId) == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "团队不存在");
    }
}
