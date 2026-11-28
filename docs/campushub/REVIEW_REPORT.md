# 架构审查与修复记录

开发 Agent 与独立架构审查 Agent 以 `ac15f7d` 为基线分别核对业务调用链、事务、Redis 与 SQL。路径中的 Java 类位于 `campus-resource-platform/src/main/java/com/john/campus/`。P1 影响权限或可能漏记，P2 是明确的资源开销或故障恢复风险。源码确认代表已找到触发路径，实验验证另外标明。

| 审查项 | 分类、位置及证据 | 处理与独立验收 |
| --- | --- | --- |
| 1 收藏 Set 不完整 | 已修复。`FavoriteServiceImpl#getFavoriteStatus` 走用户资料唯一索引，不读取旧集合。 | 复用资料生命周期验收的两条历史收藏和恢复并发测试。 |
| 2 收藏取消并发与缓存漂移 | 已修复关系查询。`FavoriteServiceImpl#favorite` 的关系及计数同事务，恢复零影响时使用当前读。榜单热度仍是提交后的派生数据。 | 重跑真实 MySQL 恢复并发，保持一次计数。独立观察榜单副作用。 |
| 3 下载同步整 Hash 读取 | P2，红测复现。`DownloadDeltaSyncServiceImpl#readValidBatchDeltas` 基线通过 `entries` 获取全部成员，再限制持久化规模。 | 改 HSCAN 后验证重复、上限、关闭、异常重试、损坏数据和真服务多轮对账。Redis 响应量另测。 |
| 4 SET NX 与 HINCRBY 分开 | P1 已修复。旧包真实复现统计 Hash 写入失败造成重试漏记。`DownloadServiceImpl#tryCountDownload` 现调用一个 Lua 脚本。 | 明确失败时在脚本里删除本次标记，客户端超时只返回未确认。错型、溢出、并发与落库验收通过。 [验证](TEST_REPORT.md) |
| 5 用户和 IP 两层限流 | 语义取舍。`DownloadRateLimiterImpl#checkDownloadLimit` 先检查用户再检查 IP，IP 拒绝仍占用户额度，现有行为符合请求尝试计数。 | 补 NAT 多账号隔离与 Redis 不可用测试，按产品是否要求原子配额决定改动。 |
| 6 下载票据简化 | 保留。`DownloadServiceImpl#consumeDownloadTicket` 使用用户、记录和版本绑定的一次性比较删除，已覆盖历史同文件重审。 | 保留过期窗口；迁移兼容长期不再使用时再删旧记录值分支。 |
| 7 事务提交后缓存删除失败 | 已补访问时修复。`ResourceServiceImpl#getPublicDetail` 先查状态和版本，两次缓存检查均使用该版本。 | 保留旧 Key 模拟删除失败，验证待审核拒绝及重审后多请求合并回源。 [验收](TEST_REPORT.md#详情缓存版本补偿) |
| 8 文件孤儿 | P2，源码确认。`FileServiceImpl` 在文件写入和数据库最终提交之间存在进程崩溃窗口。 | Phase 2 用持久上传状态、隔离暂存、宽限期和双向对账。验证文件成功但 DB 失败时仍可恢复且不误删引用对象。 |
| 9 排行榜分页漂移 | P2，源码确认。`RankingServiceImpl` 和 `HotRankingMaintenanceServiceImpl` 使用可变 ZSet 的 offset 扫描，分数换位时可能重复或跳过。 | 构造跨批次更新对照，先在公开列表内按 ID 去重，是否要求候选完全稳定由产品语义决定。 |
| 10 重建与快照 | P2，取舍和待实验。总榜 `RENAME` 和实时写由同一读写锁协调，MySQL 下载增量未同步时，重建基准可能短暂偏低。 | 注入重建竞争，观测延迟、队列和快照滞后。对账 Redis、MySQL 及 pending 批次。 |
| 11 JWT 与刷新 | P1 已修复。`AdminAuthorization#requireCurrentAdmin` 先验证签发角色，再查账号当前启用状态与管理员角色。 | 七个后台入口共用授权。检查发生在业务操作前，覆盖撤权提交后的新授权，已通过检查的在途操作可能完成。 [测试](TEST_REPORT.md) |
| 12 查询和索引 | 混合。下载历史 N+1 已改批量。`SearchServiceImpl` 的 `int` offset 存在乘法溢出，`ResourceMapper.xml` 前置通配和深 OFFSET 待实测。 | 先在隔离库复现极端页码，并在同规模上比较执行计划。查询限制、键集分页和全文各自验证后选择。 |

## HSCAN 差异审查

独立审查确认游标会关闭，选入的字段数量有上限，有效增量仍在 MySQL 提交后才被确认。审查发现两项 P2。对历史手工产生的非标准正数字段，最终实现保留批次并记录 WARN，防止同一资料的数字别名占用同一幂等键后发生静默丢数。发现告警时检查 Redis 剩余批次与 MySQL 幂等明细，调度状态 `COMPLETED` 仅表示调用正常返回。性能脚本已改为自启独立 Redis，合成 key 设 TTL，指标仅描述 RESP 响应与客户端读耗时。独立复核确认两项 P2 已关闭。

[复现与测试](TEST_REPORT.md) · [性能证据](BENCHMARK_REPORT.md) · [实施路线](PROJECT_ROADMAP.md)

## Phase 1 管理员授权复审

独立审查确认审核和总榜重建的七个入口均经过共享授权，账号查询只返回是否匹配，失败时终止业务。回滚用例用正常管理员通过权限检查后，让 MySQL 触发器拒绝审核流水写入。审查另指出集成测试脚本重建 `user` 的风险，修复后在首个 `@Sql` 之前核对实际数据库名属于专用审核测试库。

## Phase 1 下载计数复审

独立审查确认脚本只删除当前执行取得的标记，客户端超时时保留 Redis 结果，榜单只在计数确认后更新。两处下载页面改以统计是否确认提示。Redis 竞争用例与真实 MySQL 排空分别验证，串行基准在每组结束后删除该组的合成 Key。该基准只报告计数路径的实测延迟。 [下载测试](TEST_REPORT.md#phase-1-下载计数原子化)

## Phase 2 对象存储首轮复审

审查指出初选 SDK 存在官方已披露的高危漏洞，交付版本改用 MinIO Java `9.0.4`，匹配 OkHttp JVM 及 Kotlin 运行时后重跑构建和真实服务。读取以数据库存储类型为准，发生不确定提交时保留对象。桶策略和实际身份通过 6 MiB 上传验证，已有本地任务继续过滤为本地文件。 [官方安全公告](https://github.com/minio/minio-java/security/advisories/GHSA-h7rh-xfpj-hpcm) · [真实服务验收](TEST_REPORT.md#phase-2-私有对象存储兼容读写)

服务端安全复核将测试用的社区版本限定为隔离用途。部署文档明确生产制品需独立验证；该限制和 Java SDK 版本分别检查。 [部署安全边界](OBJECT_STORAGE.md#启用与复验)

## 详情缓存版本补偿复审

独立审查确认公开状态门禁优先，两次 Redis 读取精确匹配版本，回填保持在锁内。旧请求不删除合法新版快照。Redis 重启或看门狗失锁时可能发生旧快照写入，随后读取仍需 MySQL 版本门禁并可再次修复。滚动部署中旧实例继续执行原回填路径，整批切换后应复测。 [测试](TEST_REPORT.md#详情缓存版本补偿)
