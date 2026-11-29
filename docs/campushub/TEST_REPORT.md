# Phase 0 测试与故障验证

## 上传去重与授权幂等

- `mvn -B clean verify` 在隔离 MySQL 通过 321 项，0 失败、0 错误和 0 跳过。用模拟的相同 MD5、相同大小但不同字节复现旧上传授权缺陷。修复后普通查重和唯一键竞争回退均拒绝复用，保留已有文件，既有文件和授权数据兼容。
- Spring Boot、MySQL 和 Redis 使用专用端口与合成账号。4 路同一拥有者与 4 路第二用户请求并发上传相同内容，全部复用原 `fileId`，最终一条文件记录、两条授权和 `ref_count=2`。在临时库使计数更新溢出，第三用户授权随事务回滚。
- 独立复审确认比对和竞争清理只影响新上传尝试。原 `/files/check` 的已授权 MD5 预检继续兼容。存量 `ref_count` 未重算，物理回收不得依据该列决定。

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

## Phase 1 下载计数原子化

隔离后端使用不同的 MySQL schema 与 Redis 数据库分别跑新旧包，故障只注入合成数据。

| 验证 | 结果 |
| --- | --- |
| 旧包注入 Redis `WRONGTYPE` | 旧版返回票据且取流成功，失败后去重标记仍存在。恢复统计 Hash 后同一用户重试，`counted=false`，没有新增量。 |
| 新包真实 HTTP 与中间件 | 错型和 64 位整数溢出时去重标记均释放，恢复后可计数。统计未确认时仍可用票据获取 35 字节合成文件。8 路并发签票只有 1 次确认增量。重启并启用同步任务后，Redis 3 次增量以一个 UUID 批次入库并确认，待同步 Key 清空。 |
| `mvn clean verify` | 278 项通过，0 失败、错误或跳过。模拟客户端超时，仍签发有效票据且不删除去重标记；签票失败不会执行统计。 |
| `NODE_OPTIONS=--no-experimental-webstorage npm run test:unit` 与 `npm run build` | 103 项通过，两处下载页面更新统计确认提示。构建通过，保留既有分块大小提示。 |
| `TMPDIR=/private/tmp python3 -m unittest discover -s tests/performance -p 'test_*.py'` | 46 项中 45 项通过，跳过 1 项 Windows 专属测试。真实 Redis 验证遗留标记与 TTL、错型/溢出补偿、忽略成功响应后的重试，以及 `RENAME` 与 16 路同键计数并发时的增量守恒。 |

超时由 Java 单测注入，真实 Redis 用例模拟调用方丢弃已成功的响应。两个验证都需保留 Redis 原状态。Redis 崩溃、持久化及故障切换采用现有运维保障，未纳入本次演练。回退时旧包可读相同 Redis Key 和 MySQL 数据，旧计数窗口会随回退重新出现。 [独立审查](REVIEW_REPORT.md) · [性能对照](BENCHMARK_REPORT.md)

### Phase 1 当前集成分支复验

在 `424efc3` 重新打包，依次验收 `d7cf303` 的管理员撤权与 `1ed2b99` 的下载计数修复。服务使用全新的隔离 MySQL、Redis 和合成文件。

| 顺序 | 验证与结果 |
| --- | --- |
| 1. 管理员撤权 | 审核、榜单和 JWT 专项 36 项通过。同一枚已签发令牌在降权、禁用两种情况下访问七个后台入口，14 次返回 `40301`。资料版本、审核流水和榜单哨兵保持一致。 |
| 2. 下载去重与计数 | 下载接口与增量同步专项 25 项、真实 Redis Lua 专项 4 项、下载提示前端专项 4 项通过。真实 HTTP 注入错型及溢出均能恢复重试，八路并发只确认一次增量，重启后 3 次合成增量在同一批次确认入库。 |
| 当前后端整体回归 | `mvn verify` 通过 284 项，0 失败、错误或跳过。 |

独立复审确认后续 MinIO 接入只替换授权通过后的文件读取，详情缓存改动未进入这两条链路。复验日志与脱敏结果留在 `tmp/campushub-phase1-recheck-424efc3/`。

## Phase 2 私有对象存储兼容读写

使用固定 `RELEASE.2025-10-15T17-29-55Z` 源码和 Go 1.26.11 构建的 ARM64 MinIO，接线到端口 `29000` 的隔离服务。源码压缩包 SHA-256 为 `be6d0bd3696c3a13a35f02d3a0280b64319c67918b4501c5c3d87f96d000085c`。应用使用桶级账号，管理账号只创建桶和授予策略。此服务端版本用于隔离兼容测试，生产启用需要换经修复的制品并重验。 [部署安全边界](OBJECT_STORAGE.md#启用与复验)

| 验证 | 结果 |
| --- | --- |
| `mvn clean verify` | 后端 281 项全通过，0 失败、错误和跳过。包含未知存储类型、受限读路径、本地保护隔离、MinIO 元数据和不确定提交保护。 |
| 本地和 MinIO 真实 HTTP | 已有本地 32 字节、MinIO 33 字节对象均通过审核预览、通过审批和一次性票据取流核对。私有桶匿名读返回 403。 |
| 去重和应用权限 | 改用 MinIO 写入后相同本地文件继续复用原 ID。未授权用户预检拿不到对象文件 ID，实际上传后获得同一文件引用权。受限应用账号写入 6,291,456 字节成功。 |
| 模拟对象服务停止与恢复 | 对象预检、新写、签票均返回 `50301`，失败签票没有写下载流水。本地仍可下载。恢复服务并切回本地写入后，原对象仍能下载，新文件登记为本地。 |
| `docker compose config --quiet` | 基础及 MinIO 合并配置均通过。实际链路使用原生编译服务，Compose 镜像未启动。 |

浏览器沿用既有上传、审核和下载交互。桶恢复需独立演练。 [对象存储部署](OBJECT_STORAGE.md)

## 浏览器分片上传

隔离验证使用旧库初始化后的独立 MySQL Schema，随后应用分片迁移，确认原有分类记录仍在。两个打包 Spring Boot 实例连接同一 MySQL、Redis 和 MinIO 私有桶。

| 验证 | 实际结果 |
| --- | --- |
| `mvn clean verify` | 337 项通过，0 失败、错误或跳过。 |
| `npm run test:unit`、`npm run build` | 122 项通过，生产构建通过。Vite 保留大于 500 kB 的包体积提示。 |
| `docker compose config --quiet` | 基础文件与 MinIO 扩展组合通过配置解析。 |
| 双实例真实 HTTP | 56 MiB 文件分成 12 片；在两实例间并发补传缺失分片。重传已存在分片仍验证摘要。6 路完成请求最终返回同一个文件 ID，只有一份完成记录且引用计数无重复。 |
| 故障与隔离 | 越权读取及写入拒绝。模拟暂存分片丢失后仅补传该分片；完成令牌过期后重试通过。取消、会话过期及旧请求在清理后迟到写入均完成对账，已登记文件仍可读取。 |
| 浏览器提交 | 隔离账号重选同一 56 MiB 文件，两项进度均达 100%，页面确认复用同一文件，填写资料后显示待审核。 |

记录为端到端和故障验收，吞吐量与延迟暂无独立压测结果。 [配置和回退](OBJECT_STORAGE.md#浏览器分片上传)

## 总榜重建失败反馈

| 验证 | 结果 |
| --- | --- |
| 旧版专项红测 | 提交 `3986770` 的 13 项用例中，两项复现手动和定时重建对 Redis 发布异常的误报。 |
| 新版 `mvn clean verify` | 341 项通过，0 失败、错误或跳过。覆盖旧榜保留、锁释放、定时竞争跳过、定时监控 `FAILED` 以及后台 HTTP 500/业务码 50001。 |
| 真实 MySQL 与 Redis 故障对照 | 在独立测试库临时改名资料表，实际请求旧版返回 HTTP 200，新版返回 HTTP 500。两版故障时 Redis 旧榜分数仍为 77，恢复表名并重试后都发布分数 23。 |

临时榜由下一次执行清理。若 Redis 已执行替换但响应丢失，客户端只能确认请求失败，运维日志记为完成状态未确认。

## 审核通知异步验收

使用独立 MySQL Schema、Redis、ARM64 RabbitMQ 4.4.1 容器和打包的 Spring Boot。对新增表使用旧版初始化加迁移，预置分类记录完整保留。

| 验证 | 实际结果 |
| --- | --- |
| `mvn clean verify` | 344 项通过，0 失败、错误或跳过。注入通知唯一键冲突，资料状态和审核流水一并回滚。验证审核版本快照和收件人隔离。 |
| `npm run test:unit`、`npm run build` | 125 项通过，生产构建成功。换账号立即隐藏旧消息并取消请求，即使旧响应晚到也无法写回。Vite 仍有包体积提示。 |
| `docker compose config --quiet` | 基础、MinIO 和 RabbitMQ 三份配置合并通过。 |
| RabbitMQ 中断、恢复和冷启动 | Broker 停止时审核照常提交，并留下待投递事件。Broker 恢复后消息自动送达。独立验证：默认 `off` 从未迁移的库启动；启用后在 Broker 已停止的条件下启动并成功登记审核通知。 |
| 消费幂等与死信 | 相同事件额外投递三次仍只有一条通知。无效消息进入 Broker 诊断死信。撤掉绑定时发布端记录未确认，重建绑定后自动补投。把隔离记录推进到最终尝试上限后，管理员可在应用中重放。旧管理员令牌降权后被拒。 |
| 浏览器 | 真实登录后看到四条审核通知和可见原因。标记已读后，同一条通知保留，未读标识消失。 |

确认响应丢失后的客户端宕机由租约与事件幂等设计覆盖。本次故障实验验证路由返回、Broker 离线、重复投递与人工重放，尚无精确截断 ACK 的生产式故障实验。 [启用、回退与许可](AUDIT_NOTIFICATIONS.md)

## 全文检索异步验收

使用独立 MySQL、Redis、RabbitMQ 4.4.1、Tika 3.4.0、启用 SmartCN 的 Elasticsearch 9.5.7 和 Vue。后端使用打包应用，文件和数据库均为合成测试数据。按旧初始化脚本建库后执行全文迁移，原有分类记录仍可读取。

| 验证 | 实际结果 |
| --- | --- |
| `mvn clean verify` | 358 项通过，0 失败、错误或跳过。真实 MySQL 覆盖旧版及同版任务幂等、较新版本重排、过期索引代际禁止完成。另覆盖文件可用性拒绝、解析过程中版本变化、权限候选过滤及降级。 |
| `npm run test:unit` 和 `npm run build` | 126 项通过，前端生产构建成功。HTML 形状的正文作为文本展示。Vite 仍有包体积提示。 |
| 文档提取 | 实际上传 TXT、PDF、DOCX、PPTX 并经管理员审批，使用只出现在正文里的词命中。SmartCN 能切出「数据库」和「索引」，浏览器将 Word 正文中的「哈希表」高亮。 |
| 审核与可见性 | 待审、拒绝和其他用户无法访问的资料未进入公开搜索。故意停止 RabbitMQ 让 Elasticsearch 保留旧正文，通过真实接口编辑、拒绝、重审和直接删除，旧正文查询均为 0 条、0 页。恢复后新正文入索引。下架和删除写出无正文的墓碑。 |
| 乱序与重建 | 下架后重投旧 RabbitMQ 事件，旧外部版本写入被 Elasticsearch 拒绝。删除测试物理索引后，新 UUID 触发已有版本重排，受控别名、SmartCN 映射与正文命中恢复。 |
| `docker compose config --quiet` | 基础、RabbitMQ 和全文搜索扩展合并通过。 |

真实解析样本使用本地文件存储。旧版 DOC/PPT、OCR、生产负载及超出 500 候选范围的检索未在本轮实测。 [全文检索与部署](FULL_TEXT_SEARCH.md)

## 详情缓存版本补偿

- 修复前，`ResourceServiceImplCacheTest#reapprovalShouldNeverWriteSnapshotOutsideTheSharedCacheLock` 的红测因 `ResourceServiceImpl.java:258` 在锁外回填而失败。修复后，公开详情的完整查询经缓存服务同一把锁协调。
- `mvn verify` 通过 284 项。用例覆盖旧快照、锁内已出现新版、较新缓存保护、锁超时、写入失败以及回源观察到下架。
- 真实 HTTP 对照复用隔离 MySQL、Redis 与打包应用。先令 Redis 保存旧公开内容，数据库变回待审且保留缓存，两个版本均拒绝请求。重新发布后发起 12 路请求，两个版本均返回新标题和 revision 3。新版只执行一次完整 MySQL 详情查询与一次详情 Key 回填。 [性能记录](BENCHMARK_REPORT.md#详情缓存修复并发对照)

该方式在公开访问时修复快照。Redis 重启、失锁或空闲资料仍有 TTL 回收，MySQL 可见性和版本门禁继续生效。 [独立复审](REVIEW_REPORT.md#详情缓存版本补偿复审)
