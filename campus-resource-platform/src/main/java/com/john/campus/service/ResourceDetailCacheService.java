package com.john.campus.service;

import com.john.campus.vo.ResourceDetailVO;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 公开资料详情缓存边界，只处理与用户无关的详情快照和审核状态变更后的失效。
 */
public interface ResourceDetailCacheService {

    /**
     * 查询并校验公开详情缓存，缓存缺失、坏值或 Redis 故障时统一按未命中返回。
     */
    Optional<ResourceDetailVO> getPublicDetail(long resourceId);

    /**
     * 两次读取都使用 MySQL 已确认的公开版本，未命中后按资料加锁并二次检查。
     * 只有持锁且加载结果与预期版本一致时才回填。
     * loader 的业务异常必须原样传播，缓存层不得重试业务加载。
     */
    ResourceDetailVO getOrLoad(long resourceId, long expectedRevision, Supplier<ResourceDetailVO> loader);

    /**
     * 提交后删除缓存。删除失败时，由当前公开版本的访问触发持锁回填，空闲旧键按 TTL 过期。
     */
    void invalidate(long resourceId);
}
