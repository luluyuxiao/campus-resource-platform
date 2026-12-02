package com.john.campus.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.LoginUser;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.User;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.UserMapper;
import com.john.campus.service.impl.AdminAuthorization;
import com.john.campus.service.impl.AdminRankingServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

/** 管理员总榜重建服务测试：权限检查必须在调用 Redis 重建前完成。 */
@ExtendWith(MockitoExtension.class)
class AdminRankingServiceImplTest {

    private static final long USER_ID = 90001L;

    @Mock
    private UserMapper userMapper;
    @Mock
    private HotRankingMaintenanceService hotRankingMaintenanceService;
    private AdminRankingService adminRankingService;

    @BeforeEach
    void setUp() {
        adminRankingService = new AdminRankingServiceImpl(new AdminAuthorization(userMapper), hotRankingMaintenanceService);
    }

    @AfterEach
    void clearUserContext() {
        // 避免 ThreadLocal 在测试线程复用时污染下一条用例。
        UserContextHolder.clear();
    }

    @Test
    void adminShouldTriggerAllHotRankingRebuild() {
        UserContextHolder.set(new LoginUser(USER_ID, User.ROLE_ADMIN, "admin-jti"));
        when(userMapper.existsWithRoleAndStatus(USER_ID, User.ROLE_ADMIN, User.STATUS_NORMAL)).thenReturn(true);

        adminRankingService.rebuildAllHotRanking();

        verify(hotRankingMaintenanceService).rebuildAllHotRanking();
    }

    @Test
    void studentShouldBeForbiddenBeforeTriggeringRebuild() {
        UserContextHolder.set(new LoginUser(USER_ID, User.ROLE_STUDENT, "student-jti"));

        assertThatThrownBy(adminRankingService::rebuildAllHotRanking)
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN.getCode());
        verifyNoInteractions(userMapper, hotRankingMaintenanceService);
    }

    @Test
    void anonymousCallerShouldBeRejectedBeforeTriggeringRebuild() {
        assertThatThrownBy(adminRankingService::rebuildAllHotRanking)
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.UNAUTHORIZED.getCode());
        verifyNoInteractions(userMapper, hotRankingMaintenanceService);
    }

    @Test
    void staleAdminShouldBeForbiddenBeforeTriggeringRebuild() {
        UserContextHolder.set(new LoginUser(USER_ID, User.ROLE_ADMIN, "admin-jti"));
        when(userMapper.existsWithRoleAndStatus(USER_ID, User.ROLE_ADMIN, User.STATUS_NORMAL)).thenReturn(false);

        assertThatThrownBy(adminRankingService::rebuildAllHotRanking)
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(ErrorCode.FORBIDDEN.getCode());
        verifyNoInteractions(hotRankingMaintenanceService);
    }

    @Test
    void accountLookupFailureShouldNeverTriggerRebuild() {
        UserContextHolder.set(new LoginUser(USER_ID, User.ROLE_ADMIN, "admin-jti"));
        var lookupFailure = new DataAccessResourceFailureException("fixture database unavailable");
        when(userMapper.existsWithRoleAndStatus(USER_ID, User.ROLE_ADMIN, User.STATUS_NORMAL)).thenThrow(lookupFailure);

        assertThatThrownBy(adminRankingService::rebuildAllHotRanking).isSameAs(lookupFailure);
        verifyNoInteractions(hotRankingMaintenanceService);
    }
}
