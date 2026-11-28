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
