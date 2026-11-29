package com.john.campus.service;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.TeamSpace;
import com.john.campus.enums.SpaceRole;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.SpaceMapper;
import com.john.campus.mapper.SpaceMapper.Membership;
import com.john.campus.mapper.SpaceMapper.TeamSummary;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SpaceService {
    public record Overview(List<TeamSummary> teams, List<TeamSummary> invitations) {}
    public record TeamDetail(long id, String name, SpaceRole role, List<Membership> members) {}

    private final SpaceMapper mapper;
    private final SpaceAccess access;

    public SpaceService(SpaceMapper mapper, SpaceAccess access) {
        this.mapper = mapper;
        this.access = access;
    }

    public Overview overview() {
        long actor = UserContextHolder.getRequiredUserId();
        access.requireEnabled(actor);
        List<TeamSummary> teams = mapper.selectUserTeams(actor);
        return new Overview(teams.stream().filter(TeamSummary::accepted).toList(),
                teams.stream().filter(team -> !team.accepted()).toList());
    }

    @Transactional
    public TeamSummary create(String name) {
        long actor = UserContextHolder.getRequiredUserId();
        access.requireEnabled(actor);
        TeamSpace team = new TeamSpace();
        team.setName(name.strip());
        mapper.insertTeam(team);
        mapper.insertMembership(team.getId(), actor, SpaceRole.OWNER, true);
        return new TeamSummary(team.getId(), team.getName(), SpaceRole.OWNER, true);
    }

    @Transactional(readOnly = true)
    public TeamDetail team(long teamId) {
        SpaceRole role = access.requireMember(teamId, UserContextHolder.getRequiredUserId());
        TeamSpace team = mapper.selectTeam(teamId);
        return new TeamDetail(teamId, team.getName(), role, mapper.selectMembers(teamId, role != SpaceRole.MEMBER));
    }

    @Transactional
    public void invite(long teamId, String username) {
        long actor = UserContextHolder.getRequiredUserId();
        access.lockTeam(teamId);
        if (access.requireMember(teamId, actor) == SpaceRole.MEMBER) throw forbidden();
        Long target = mapper.selectEnabledUserId(username.strip());
        if (target == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "用户不存在");
        if (mapper.selectMembership(teamId, target) != null) {
            throw conflict("该用户已在团队中或有待处理邀请");
        }
        mapper.insertMembership(teamId, target, SpaceRole.MEMBER, false);
    }

    @Transactional
    public void join(long teamId) {
        long actor = UserContextHolder.getRequiredUserId();
        access.lockTeam(teamId);
        access.requireEnabled(actor);
        if (mapper.acceptInvitation(teamId, actor) == 0) access.requireMember(teamId, actor);
    }

    @Transactional
    public void leave(long teamId) {
        long actor = UserContextHolder.getRequiredUserId();
        access.lockTeam(teamId);
        access.requireEnabled(actor);
        Membership current = mapper.selectMembership(teamId, actor);
        if (current == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "团队不存在");
        if (current.role() == SpaceRole.OWNER) throw conflict("请先转让团队所有权");
        mapper.deleteMembership(teamId, actor);
    }

    @Transactional
    public void changeRole(long teamId, long target, SpaceRole role) {
        long actor = UserContextHolder.getRequiredUserId();
        access.lockTeam(teamId);
        if (access.requireMember(teamId, actor) != SpaceRole.OWNER) throw forbidden();
        if (actor == target) throw conflict("请选择其他成员");
        access.requireMember(teamId, target);
        if (role == SpaceRole.OWNER) mapper.updateRole(teamId, actor, SpaceRole.ADMIN);
        mapper.updateRole(teamId, target, role);
    }

    @Transactional
    public void remove(long teamId, long target) {
        long actor = UserContextHolder.getRequiredUserId();
        access.lockTeam(teamId);
        SpaceRole role = access.requireMember(teamId, actor);
        if (role == SpaceRole.MEMBER || actor == target) throw forbidden();
        Membership member = mapper.selectMembership(teamId, target);
        if (member == null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "成员不存在");
        if (member.role() == SpaceRole.OWNER || role == SpaceRole.ADMIN && member.role() != SpaceRole.MEMBER) {
            throw forbidden();
        }
        mapper.deleteMembership(teamId, target);
    }

    private BusinessException conflict(String message) {
        return new BusinessException(ErrorCode.RESOURCE_STATUS_INVALID, message);
    }

    private BusinessException forbidden() {
        return new BusinessException(ErrorCode.FORBIDDEN);
    }
}
