# Phase 0 测试与故障验证

2026-11-28。使用本机隔离 MySQL 端口 `23316`、Redis 端口 `26389`、后端端口 `28082` 及合成上传目录。准备阶段通过原 API 完成注册、上传、资料提交及审核流转。独立审查 Agent 只读审查，本地测试由开发 Agent 执行。

| 验证 | 命令或方法 | 结果 |
| --- | --- | --- |
| HGETALL 红测 | `mvn -Dtest=DownloadDeltaSyncServiceImplTest#shouldReadSyncingHashWithCursorInsteadOfLoadingAllFields test` | 基线断言真实失败。Mockito 记录 `DownloadDeltaSyncServiceImpl.java:163` 调用 `entries`。 |
| 后端全量及打包 | 内层工程副本运行 `mvn clean verify`，`MYSQL_TEST_URL` 指向新的隔离审核库 | 273 项通过，0 失败、错误或跳过。HSCAN 单测覆盖上限、重复、关闭及异常、最后指针、UUID 重试与非标准数字字段保留。 |
| 前端 | `NODE_OPTIONS=--no-experimental-webstorage npm run test:unit`、`npm run build` | 33 文件，103 项通过。Vite 构建通过，仍有入口分块大小提示。 |
| 压测工具 | `TMPDIR=/private/tmp python3 -m unittest discover -s tests/performance -p 'test_*.py'` | 42 项中 41 通过，1 项为 Windows 专属用例跳过。使用真实路径避免 macOS `/tmp` 的符号链接触发防护。 |
| JMeter 基线与回归 | 新旧版本分别执行普通搜索、单热点详情各 8 线程 | 四轮稳态均无 HTTP 或业务断言错误。 [性能基准](BENCHMARK_REPORT.md) |
| 真实 MySQL、Redis 重启对账 | 合成旧批次 1,200 个有效字段外加 1 个无效字段，新 live Hash 单独写增量 7。首轮后正常终止后端，随后保留两中间件重启 | 首轮同 UUID 确认 500 项，旧 Hash 剩 701 项，live 值仍为 7。恢复后旧 UUID 共 1,200 条确认明细，对应 1,200 个计数均为 2，合计 2,400。新增量由另一 UUID 单独确认 7 次下载。无效字段已删除，三个积压 Key 均清空，Redis 报告 4 次 HSCAN。 |

独立审查后，人工写入的 `0101` 一类正数字段保持原样。现有增量写入路径会生成规范字段。发现历史别名时该轮停止并记录批次，保留内容供运维结合幂等明细核对。数据库持久化失败与 Redis 确认失败通过单测注入，验证同 UUID 重试路径。真实中间件场景验证的是完成首轮提交后的正常重启。

可用 [业务闭环验收](../test/2026-11-28-resource-lifecycle-report.md) 追溯旧版生命周期与管理员预览。本轮可靠性修补使用原有 API、表结构和 Redis Keys。 [审查记录](REVIEW_REPORT.md)

## Phase 1 管理员权限时效

2026-11-28 在独立 MySQL `23317`、Redis `26390` 和打包后端 `28083` 验收。

| 验证 | 结果 |
| --- | --- |
| `mvn -Dtest=AuditServiceDatabaseIntegrationTest#authenticatedAdminShouldLoseAuditAccessAfterAccountChanges test`，变更前 | 降权后仍能完成只读待审查询，期望拒绝的断言失败。 |
| `mvn clean verify`，变更后 | 276 项通过，0 失败、错误或跳过。覆盖当前账号降权、禁用、删除、查询失败和审核流水插入失败后事务回滚。 |
| 真实 JWT 和 MySQL 的 HTTP 回归 | 管理员可预览原文件并重建榜单。同一令牌在降权后与禁用后分别请求七个入口，14 次均返回 HTTP 403/`40301`，资料版本、审核记录和榜单哨兵保持一致。新提权前的普通 Access 仍被拒绝，刷新后可用；无令牌 `40101`，退出后的旧令牌 `40105`。 |
| 审核测试库防护反例 | 实际库名不符合专用审核测试库格式时，`@BeforeAll` 拒绝且保留该隔离库的 `user` 哨兵。测试用 `MYSQL_TEST_URL` 的库名匹配 `(campus_resource_platform\|campushub_[a-z0-9_]+)_audit_(test\|fixture)`。 |

权限检查以当前请求首次进入后台服务时为界。已经通过检查的操作可能完成。 [认证与会话](../modules/01-auth-token-lifecycle.md) · [独立审查](REVIEW_REPORT.md)
