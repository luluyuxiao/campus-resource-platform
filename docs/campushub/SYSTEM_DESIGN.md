# CampusHub 系统设计

## 当前运行链路

| 模块 | 入口与事实来源 | 关键并发约束 |
| --- | --- | --- |
| 认证 | `AuthController → AuthServiceImpl / AuthSessionService → UserMapper / Redis` | BCrypt、JWT、Refresh Token 轮换和会话撤销。审核和手动总榜重建在 `AdminAuthorization` 复核 MySQL 角色与账号状态，仍要求签发时为管理员。 |
| 上传与审核 | `FileController → FileServiceImpl → FileStorageService / FileInfoMapper`；`AuditController / ResourceController → Service → ResourceMapper` | 文件按 MD5 和大小去重，引用权由 MySQL 授权表记录。文件按存储类型选择本地或私有 MinIO。资料修改、审核及删除使用版本和状态条件。 [对象存储](OBJECT_STORAGE.md) |
| 搜索与详情 | `SearchController / ResourceController → SearchServiceImpl / ResourceServiceImpl → ResourceMapper` | 搜索 SQL 仅返回已通过资料。详情读取时先用 MySQL 校验公开状态及版本，再使用 Redis 公共缓存。 |
| 下载与热度 | `DownloadController → DownloadServiceImpl → DownloadRateLimiter / Redis / DownloadRecordMapper` | 用户与 IP 限流，版本票据由 Lua 比较删除。签票统计用一个 Lua 写去重标记和增量，明确失败时撤销本次标记。增量从 live Hash 隔离到 UUID 批次，经 MySQL 幂等事务后 HDEL。 |
| 收藏与排行榜 | `FavoriteController → FavoriteServiceImpl → MySQL`；`RankingController → RankingServiceImpl → Redis ZSet / MySQL` | 收藏关系和计数同事务，普通用户收藏状态按唯一键点查。Redis 周期榜按上海自然日、周、月分桶，公开候选以 MySQL 过滤。 |

## 演进中的数据流

```mermaid
flowchart LR
    A[Vue] --> B[Spring Boot 模块化单体]
    B --> C[(MySQL 资料、ACL、事务事件)]
    B --> K[(Redis 缓存、限流、时间线)]
    B --> F[文件模块 本地与 MinIO]
    C --> O[Outbox 投递器]
    O --> Q[RabbitMQ]
    Q --> W[Tika 解析与索引作业]
    W --> E[(Elasticsearch)]
    B --> E
    B --> G[授权检索与问答]
```

图中已实现本地文件与私有 MinIO 的读写共存。Outbox、RabbitMQ、Tika、Elasticsearch 和问答为待交付设计。第一批消息使用同一个 MySQL 事务提交业务状态和 Outbox，发布确认与消费 ACK 解决可恢复交付，幂等约束和资料版本处理重复及乱序。消费端独立持久化尝试次数、下次执行时间和失败原因，确认投递与执行结果分开。

公开查询以 MySQL 的最新发布版本为准。Elasticsearch 返回候选，服务按同一资料 ID 与版本批量复核后再返回高亮，并避免以未授权候选计数生成聚合与建议。团队后续加入成员与实时权限检查，索引投影不能发放权限。文件存储只暴露完成并授权的对象，预签名 URL 限用途、对象、时效，服务端回收按数据库状态和重复对账推进。

通知一期用持久收件箱和可重放的确定性事件 ID。Feed 初始读扩散，以 `(published_at, id)` 游标解决同毫秒顺序，Redis ZSet 只作可重建的热路径。随着粉丝量与发帖频率形成收益阈值后，再引入分层分发。RAG 复用权限查询，检索候选内容与提示资料均视为不可信数据。

[数据结构](DATABASE_DESIGN.md) · [技术决策](TECHNICAL_DECISIONS.md)
