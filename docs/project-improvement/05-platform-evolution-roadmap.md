# 平台演进审查与实施路线

起点为 `main` 的 `3b6b699`。审查覆盖 Vue 入口、JWT 拦截器、Service 事务、Mapper SQL、初始化与迁移、Redis 缓存与任务、部署配置以及现有测试和压测脚本。历史审计的文件授权、活动资料唯一约束、一次性下载票据和自然周期榜已有实现，可继续复用。

## 当前调用链与数据边界

| 调用链 | 事实来源与派生数据 |
| --- | --- |
| `FileController → FileService → FileStorageService → ResourceService` | `file_info` 保存物理文件，`user_file_authorization` 保存引用授权，`resource` 保存资料。`(uploader_id, file_id, active_duplicate_guard)` 约束待审核和已通过资料的重复提交。文件校验和去重定位复用 Redis String。 |
| `AuditController → AuditService → ResourceMapper / AuditRecordMapper` | 资料状态和审核流水同一 MySQL 事务落库。管理员取流通过资料关联的 `file_id` 查正常文件，并复用可用性和存储路径边界。公开详情使用 Redis String，榜单使用 ZSet。 |
| `SearchController → SearchService → ResourceMapper` | SQL 固定 `status = 1`，按元数据做模糊查询、筛选和白名单排序。热词按上海自然周期写 ZSet。 |
| `DownloadController → DownloadService → DownloadRateLimiter` | 记录保存资源和文件 ID，取流带一次性 Redis 票据并重新验证可见性。限流用 ZSet 和 Lua，增量用 Hash；隔离批次由 UUID 标记，MySQL 批次明细去重。 |
| `FavoriteController → FavoriteService → FavoriteMapper / ResourceMapper` | `favorite` 用 `(user_id, resource_id)` 唯一约束，收藏关系和资料计数同事务。原实现另维护用户收藏 Set。 |
| `AuthController → AuthSessionService → JwtAuthenticationInterceptor` | MySQL 保存账号与角色，JWT 携带身份，Redis 维护刷新会话、轮换和撤销。文件完整性任务和在线备份仍复用现有保护表与单文件锁。 |

## 审查发现

收藏模块同时从 MySQL 关系和 Redis Set 回答同一条状态。`FavoriteServiceImpl` 会用一次收藏写出只有一个成员的 Key，再把已存在的 Key 当作完整集合。全量回填也可写回刚被取消的成员。`FavoriteMapper.selectActiveResourceIdsByUserId` 仅支撑这一快照路径。第一阶段应删除重复读取路径，点查复用现有唯一索引，后续依据压测决定缓存需求。

| 优先级 | 发现 | 处理与验收 |
| --- | --- | --- |
| P1 | `AuditController.reviewFile` 已实现管理员取流，但 `ReviewManagementView` 无入口。`AuditServiceImpl` 的通过和拒绝仅以状态判断，在引入编辑和重提后会发生旧审核动作命中新内容。 | 第一阶段接入认证预览和附件。审核、文件和写请求以资料版本绑定，检查旧页面、同一版本并发操作、拒绝后重提。 |
| P1 | 公开详情缓存命中只信缓存。引入已发布资料编辑与删除后，Redis 失效失败可让旧公开状态继续返回。收藏或下载历史直接从资料表补标题也可能展示新待审内容。 | 第一阶段用数据库可见性和版本校验控制详情，历史只展示公开版本的数据。票据绑定版本，避免同文件重审通过后复活。 |
| P1 | `FavoriteServiceImpl.activateFavoriteInTransaction` 的前置公开状态检查与计数 SQL 分离，状态变化可与新增收藏交叉。 | 第一阶段把条件绑定到计数写操作，竞争失败回滚收藏关系。取消收藏继续支持此前已收藏、现已下线的资料。 |
| P1 | `JwtAuthenticationInterceptor` 使用 JWT 角色，账号降权或禁用与已经签发 Token 的可见时间有间隔。 | 独立跟踪后台身份即时复核及会话撤销。验收覆盖降权、禁用、刷新和正常管理员请求。 |
| P2 | `FileServiceImpl` 先全量计算 MD5 再落盘，`FileStorageServiceImpl` 持进程内存储路径锁写入。MD5 和大小不足以作为新流程的内容确认，秒传预检还需要复核可用性。 | 第二阶段将并发控制缩小到会话或对象，使用经过服务端核验的 SHA-256，保留历史授权与读路径。 |
| P2 | `ResourceMapper.xml` 的 `LIKE` 前后通配与标签筛选难以利用通用 B-tree 索引，缺少正文、中文分词和相关度。 | 第三阶段把正文检索交给 Elasticsearch，以 MySQL 当前版本与公开状态过滤候选，再返回高亮。 |
| P2 | `DownloadServiceImpl` 在签发票据时登记成功与增量。`DownloadDeltaSyncServiceImpl` 拉取整批 Hash 后截断，单条不可处理记录会影响同批其他增量。 | 第四阶段定义传输开始和完成的统计语义，调整增量消费边界及异常项处置，故障注入验证重试不丢不重。 |
| P2 | `RankingServiceImpl` 的总榜读取锁会与重建竞争，`HotRankingMaintenanceServiceImpl` 在可变 ZSet 上按 offset 翻页可能漏读或重复。 | 第四阶段用同一负载复测，再依据锁等待与 Redis 指令耗时选择有界扫描和重建发布方式。 |

## 实施次序与验收

第一阶段的测试和联调证据见阶段报告。 [阶段验收](../test/2026-11-28-resource-lifecycle-report.md)

| 阶段 | 预计涉及 | 方案与选择理由 | 验收 |
| --- | --- | --- | --- |
| 1. 业务闭环 | `AuditController`、`AuditServiceImpl`、`ResourceServiceImpl`、`ResourceMapper.xml`、收藏与下载 Service、`sql/`、审核和上传页面 | 复用审核与上传入口，用 MySQL 条件更新绑定用户、状态及版本。通过后的编辑重新进入待审，删除保留资料行、文件授权和历史。版本用于解决状态反复变化后的过时操作，单靠状态无法识别旧页面。 | 管理员预览与原件下载、鉴权、拒绝后重提、已发布编辑后重新审核、删除、旧票据和收藏并发。验证初始化 SQL、旧库迁移、前后端测试与独立差异审查。 |
| 2. 文件服务 | 文件服务接口、上传会话及分片 Mapper、`file_info` 迁移、部署 Compose、Vue 上传页 | 用 MinIO 私有桶承载分片，MySQL 记录会话所有者、分片状态和完成结果。续传复用会话，最终校验服务端内容和授权，失败经可重试任务补偿。保留本地读路径，迁移用双读或显式存储类型，切换前抽验摘要。现有单请求整文件方案不能恢复中断和支持无全局锁并行。 | 分片重试、重复完成、权限、错误摘要、过期清理、未提交对象回收、历史文件兼容及可回滚部署。 |
| 3. 异步与全文检索 | 审核事务、Outbox 与解析状态表、RabbitMQ/Tika/Elasticsearch 配置、检索 API、Vue 搜索页 | 审核事务同写 Outbox，投递确认后标记，消费按资料版本幂等。Tika 独立解析并约束时间、大小及资源。过时消息不能覆盖新版，删除和下架有索引撤回事件。Elasticsearch 处理中文分析、高亮与排序，MySQL 防止索引延迟暴露待审核内容。缺少 Outbox 时，事务成功与发消息之间会留下丢任务窗口。 | 投递确认丢失、重复消费、乱序、死信重放、索引重建和未公开候选过滤。保存中文语料与可复验查询集。 |
| 4. 性能与可靠性 | 下载计数、Redis 批处理、榜单、Actuator、`tests/performance`、Prometheus/Grafana Compose 与看板 | 先按场景测基线，再改下载同步、排行榜和高基数操作。指标采用稳定低基数标签，以请求错误率、延迟分位数、系统资源及业务计数共同判断。只比较同快照、同版本依赖、相同预热与负载的实际运行。 | JMeter 记录吞吐、p50/p95/p99、错误率、CPU、内存与 Redis/MySQL 压力，同时给出原始结果或复跑命令、失败边界以及并发/故障测试证据。 |

## 发布与来源

- 仓库 README 将现有应用标为作者独立设计开发。根目录未声明项目级 `LICENSE`，POM 项目许可字段为空。第一阶段的状态机、前端界面、迁移和一致性逻辑为本仓库新实现，沿用已有的鉴权、文件、MyBatis、Redis 和 Vue 接入。
- 新增 `pdfjs-dist` 6.5.438，锁文件及安装包均标为 Apache-2.0。Vite 将 PDF Worker、字体、Adobe CMap、图像解码资源和随包许可证一起发布。锁文件中的可选 Node Canvas 平台包及传递依赖许可独立记录，浏览器通过 DOM Canvas 绘制。 [PDF.js 源仓库](https://github.com/mozilla/pdf.js) · [npm 版本元数据](https://registry.npmjs.org/pdfjs-dist/6.5.438)
- RAR4/5 目录读取使用 `com.github.junrar:junrar:8.1.2`，受 UnRAR 定制许可约束。项目仅调用读取接口，未复制解析源码。许可证随 Spring Boot JAR 打包，RAR 压缩算法的复刻受许可限制。Office 正文与目录提取使用 JDK ZIP 和 XML API，按 ECMA-376 中的部件和关系实现。 [Maven Central](https://central.sonatype.com/artifact/com.github.junrar/junrar/8.1.2) · [Junrar 许可证](https://github.com/junrar/junrar/blob/v8.1.2/LICENSE) · [ECMA-376](https://ecma-international.org/publications-and-standards/standards/ecma-376/)
- 后续准入按实际制品锁定版本并核对直接和传递依赖、镜像来源及 NOTICE。MinIO 社区服务源码为 AGPLv3，官方说明社区版按源码分发。RabbitMQ 服务端为 MPL 2.0。Elastic 默认分发版采用 ELv2，包括源代码许可在内的差异以官方说明为准。Grafana 核心采用 AGPLv3。 [MinIO](https://github.com/minio/minio) · [RabbitMQ](https://www.rabbitmq.com/) · [Elastic](https://www.elastic.co/pricing/faq/licensing) · [Grafana](https://grafana.com/licensing/)
- Apache Tika、Prometheus 和 Apache JMeter 上游仓库使用 Apache-2.0。接入时仍按选用的发布物核对打包依赖及附带声明。 [Tika](https://github.com/apache/tika/blob/main/LICENSE.txt) · [Prometheus](https://github.com/prometheus/prometheus/blob/main/LICENSE) · [JMeter](https://github.com/apache/jmeter/blob/master/LICENSE)
- 每个阶段关联 API、架构、数据库变更、测试证据与迁移回滚步骤。第一阶段的运行与发布验收另见当期测试报告。现有 2026-10-28 压测属于旧提交，不纳入本阶段的性能结论。
