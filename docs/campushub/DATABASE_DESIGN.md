# CampusHub 数据模型与索引

## 现有运行结构

| 表 | 关键字段或索引 | 用途 |
| --- | --- | --- |
| `user`, `category` | 用户名唯一、分类父级及状态索引 | 登录主体、只读分类。账号状态和角色是权限事实来源。 |
| `file_info`, `user_file_authorization` | `(file_md5, file_size)` 唯一，`(user_id, file_id)` 唯一 | 文件共享存储及按用户的资料文件引用授权。 |
| `resource` | `(uploader_id,file_id,active_duplicate_guard)` 唯一、`revision`、状态与分类组合索引 | 活动资料防重、生命周期 CAS 和公开详情门禁。逻辑删除保留历史。 |
| `audit_record` | `idx_audit_resource_created` | 事务内写审核流水，按资料查历史。 |
| `favorite`, `download_record` | `uk_favorite_user_resource`、按用户和时间查历史 | 收藏幂等及两步下载记录。票据由 Redis 保存，下载统计另增量同步。 |
| `download_delta_sync_item` | `uk_download_delta_sync_batch_resource` | `(batch_id, resource_id)` 幂等，记录确认时间。 |
| `file_backup_record`, `file_integrity_event` | 单文件备份、完整性与恢复状态索引 | 在线文件保护功能的审计与可恢复状态。 |

Phase 0 的 HSCAN 修补沿用所有表、索引和 Redis Key。规范数字字段的隔离批次可由旧版继续处理，回退服务前先停止调度并等待在途事务提交。遇到 `0101` 一类数字别名时，先对账 Redis 批次和 `download_delta_sync_item`，因为旧应用会将多个别名映射到同一个 Long 键。已有库接入前执行 [数据库变更记录](../database/database-change-log.md) 中尚未执行的迁移。

## 后续设计候选

| 阶段 | 建议结构 | 不变量和回退 |
| --- | --- | --- |
| 文件 | 上传会话按用户与请求幂等键唯一，`upload_part(session_id, part_number)` 唯一，对象摘要按算法、大小与散列唯一 | `INIT → UPLOADING → COMPLETING → COMPLETED`，失败或超时有单独状态。并发完成 CAS，分片记录对账。新增字段先双读，旧本地文件仍可访问。 |
| 异步 | `outbox_event(event_id, aggregate_id, revision, status, next_attempt_at)`，待投递按状态、执行时间和 ID 扫描；`document_job(resource_id, revision, type)` 唯一 | 业务与事件同事务。投递可重复，消费按版本幂等。先停新写与消费者再回退，上架事实留 MySQL。 |
| 社区 | 空间、成员、邀请、关注、课程订阅及收件箱，成员和关注方向使用联合唯一键 | 邀请码只存摘要，状态更新检查有效期与角色。Feed 游标使用时间和资料 ID，读结果二次校验公开状态。 \(actor,event\) 或 \(recipient,event\) 作为幂等约束的候选。 |
| 检索 | Elasticsearch 保存公开资料的 ID 和版本及投影字段，个性化授权依赖 MySQL | 审核通过才生成公开投影。删除或修改提高版本，从事实源过滤旧候选。通过新索引与 alias 切换实现可回退重建。 |

MySQL 模糊搜索和深 OFFSET 先跑当前数据、索引、执行计划和真实响应分位。分词索引、组合键或游标的收益要在相同查询条件下比较。
