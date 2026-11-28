package com.john.campus.service.impl;

import com.john.campus.service.AdminRankingService;
import com.john.campus.service.HotRankingMaintenanceService;
import org.springframework.stereotype.Service;

/**
 * 管理员手动重建总榜的业务边界：只负责鉴权和委派，重建并发控制仍集中在排行榜维护服务中。
 */
@Service
public class AdminRankingServiceImpl implements AdminRankingService {

    private final AdminAuthorization adminAuthorization;
    /** 实际执行总榜构建、原子切换和分布式锁保护的维护服务。 */
    private final HotRankingMaintenanceService hotRankingMaintenanceService;

    public AdminRankingServiceImpl(AdminAuthorization adminAuthorization,
                                   HotRankingMaintenanceService hotRankingMaintenanceService) {
        this.adminAuthorization = adminAuthorization;
        this.hotRankingMaintenanceService = hotRankingMaintenanceService;
    }

    /**
     * 只有当前仍具备管理员权限的已认证用户才可以触发手动重建。
     */
    @Override
    public void rebuildAllHotRanking() {
        adminAuthorization.requireCurrentAdmin();
        hotRankingMaintenanceService.rebuildAllHotRanking();
    }
}
