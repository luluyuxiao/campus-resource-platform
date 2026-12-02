package com.john.campus.mapper;

import com.john.campus.entity.TeamSpace;
import com.john.campus.enums.SpaceRole;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface SpaceMapper {

    record Membership(long userId, String username, SpaceRole role, boolean accepted) {}
    record TeamSummary(long id, String name, SpaceRole role, boolean accepted) {}

    int insertTeam(TeamSpace team);
    TeamSpace selectTeam(@Param("id") long teamId);
    Long lockTeam(@Param("id") long teamId);
    boolean isEnabled(@Param("userId") long userId);
    Long selectEnabledUserId(@Param("username") String username);
    List<TeamSummary> selectUserTeams(@Param("userId") long userId);
    List<Membership> selectMembers(@Param("teamId") long teamId, @Param("includeInvited") boolean includeInvited);
    Membership selectMembership(@Param("teamId") long teamId, @Param("userId") long userId);
    SpaceRole selectActiveRole(@Param("teamId") long teamId, @Param("userId") long userId);
    int insertMembership(@Param("teamId") long teamId, @Param("userId") long userId,
                         @Param("role") SpaceRole role, @Param("accepted") boolean accepted);
    int acceptInvitation(@Param("teamId") long teamId, @Param("userId") long userId);
    int updateRole(@Param("teamId") long teamId, @Param("userId") long userId, @Param("role") SpaceRole role);
    int deleteMembership(@Param("teamId") long teamId, @Param("userId") long userId);
}
