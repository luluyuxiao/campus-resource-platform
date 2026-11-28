# 参考项目与公开面经

2026-11-28 从上游 README、架构说明、根目录许可和固定提交的核心源码交叉核对。下表的 CampusHub 适用点属于设计推断。参考实现用于理解取舍，未加入本仓库。教程标题中的流量或企业级描述不用于本项目的性能依据。

| 上游与类型 | 解决场景、实现和原因 | CampusHub 可用点及风险 | 许可与证据 |
| --- | --- | --- | --- |
| yu-like，教学项目 `19217f4` | 点赞、取消和热点读取。`HeavyKeeper` 用有衰减的桶近似统计热点并维护候选堆，Redis 点赞实现用 Lua 更新，MQ 版本异步发事件以缩短请求关键路径。 | 可用热点识别和两级缓存思路，先测切换率与命中收益。近似结果不能作为授权。Redis 成功而异步发送失败需补偿，`sendAsync` 不是数据库事务事件。 | 根目录未见独立许可，限参考。 [架构](https://github.com/liyupi/yu-like/tree/19217f4) · [HeavyKeeper](https://github.com/liyupi/yu-like/blob/19217f4/src/main/java/com/yuyuan/thumb/manager/cache/HeavyKeeper.java) · [消息实现](https://github.com/liyupi/yu-like/blob/19217f4/src/main/java/com/yuyuan/thumb/service/impl/ThumbServiceMQImpl.java) |
| yu-picture，教学项目 `9e6a16e` | 公共图库、个人/团队空间和协作。上传模板隔离文件处理，服务按空间校验并将图片元数据和空间配额放入数据库事务。 | 可参考空间范围、配额和存储模板。对象上传先于事务时会留下孤儿，空间权限、竞态配额及 URL 用途需要独立控制。 | 根目录未见独立许可，限参考。 [架构](https://github.com/liyupi/yu-picture/tree/9e6a16e) · [图片服务](https://github.com/liyupi/yu-picture/blob/9e6a16e/yu-picture-backend/src/main/java/com/yupi/yupicturebackend/service/impl/PictureServiceImpl.java) · [空间鉴权](https://github.com/liyupi/yu-picture/blob/9e6a16e/yu-picture-backend/src/main/java/com/yupi/yupicturebackend/manager/auth/SpaceUserAuthManager.java) |
| austin，消息平台及教学项目 `8379c02` | 多渠道消息统一生产、接收、分派和去重，MQ 接口按配置选择，以复用模板与业务入口。 | 站内通知采用消费者与接收者解耦，CampusHub 先用一种传输。模板批量分发的去重语义需结合持久业务键，不能假设实例间内存共享。 | Apache-2.0。 [架构与许可](https://github.com/ZhongFuCheng3y/austin/tree/8379c02) · [Rabbit 生产者](https://github.com/ZhongFuCheng3y/austin/blob/8379c02/austin-support/src/main/java/com/java3y/austin/support/mq/rabbit/RabbitSendMqServiceImpl.java) · [接收者](https://github.com/ZhongFuCheng3y/austin/blob/8379c02/austin-handler/src/main/java/com/java3y/austin/handler/receiver/rabbit/RabbitMqReceiver.java) |
| MallChat，IM 工程及教学项目 `f256332` | 聊天写库、事件分发和 WebSocket 给在线用户推送，发送服务保存消息后发布事件，消费者分派在线推送。 | 可借鉴持久站内消息与在线信号的分工。断线和重放仍需收件箱幂等及已读事实来源，先用普通 HTTP 拉取。 | Apache-2.0。 [架构与许可](https://github.com/zongzibinbin/MallChat/tree/f256332) · [消息发送](https://github.com/zongzibinbin/MallChat/blob/f256332/mallchat-chat-server/src/main/java/com/abin/mallchat/common/chat/service/impl/ChatServiceImpl.java) · [消费者](https://github.com/zongzibinbin/MallChat/blob/f256332/mallchat-chat-server/src/main/java/com/abin/mallchat/common/chat/consumer/MsgSendConsumer.java) |
| shortlink，短链教学项目 `02da298` | 缓存、Bloom 预检、短链分布式锁与异步统计保护跳转链路；热点回源通过二次检查抑制击穿。 | 可借鉴读路径与统计路径解耦。Bloom 初始化和数据恢复错误会造成漏服务。副作用去重、过期、数据迁移需要单独定义。 | Apache-2.0。 [架构与许可](https://github.com/nageoffer/shortlink/tree/02da298) · [跳转服务](https://github.com/nageoffer/shortlink/blob/02da298/project/src/main/java/com/nageoffer/shortlink/project/service/impl/ShortLinkServiceImpl.java) · [消息幂等](https://github.com/nageoffer/shortlink/blob/02da298/project/src/main/java/com/nageoffer/shortlink/project/mq/idempotent/MessageQueueIdempotentHandler.java) |
| PowerJob，调度中间件 `d92ad66` | 调度实例、状态、Worker 负载选择及重派，分开控制面与执行面，支撑多节点执行。 | 借鉴 job、execution、attempt 三层语义和重派。先在已有单体实现执行记录和手动重试，重复提交、超时、迟到回执仍需业务幂等。 | Apache-2.0。 [架构与许可](https://github.com/PowerJob/PowerJob/tree/d92ad66) · [调度派发](https://github.com/PowerJob/PowerJob/blob/d92ad66/powerjob-server/powerjob-server-core/src/main/java/tech/powerjob/server/core/DispatchService.java) |
| XXL-JOB，调度中间件 `693d276` | 触发、执行与完成管理。调度器用数据库锁预读任务，以时间环减小频繁读数据库成本并处理错过触发。 | 可借鉴调度与执行结果分离、耗时及恢复记录。不要直接将数据库锁调度照搬进单实例定时器，集群场景需监测抢锁、堆积和执行重放。 | 当前根许可 GPLv3，按选用版本重核。 [架构与许可](https://github.com/xuxueli/xxl-job/tree/693d276) · [调度线程](https://github.com/xuxueli/xxl-job/blob/693d276/xxl-job-admin/src/main/java/com/xxl/job/admin/business/scheduler/thread/JobScheduleHelper.java) |
| Halo，内容管理系统 `ea3de62` | 文章草稿、发布和站内搜索。Lucene 用字段权重、查询过滤和高亮让标题优先，并筛选公开、已发布和未回收内容。 | 借鉴内容发布状态、字段排序和校验。CampusHub 增加查询返回前的 MySQL 版本门禁，高亮及建议不从未授权候选推导。 | 根许可 GPLv3。 [架构与许可](https://github.com/halo-dev/halo/tree/ea3de62) · [索引与查询](https://github.com/halo-dev/halo/blob/ea3de62/application/src/main/java/run/halo/app/search/lucene/LuceneSearchEngine.java) |
| RAGFlow，知识检索系统 `70ed4c9` | 当前上游由 Go 主流程承担知识问答和检索。源码区分 BM25 和纯向量召回，并在检索请求携带租户、授权数据集和重排候选限制。 | 借鉴分离检索、重排、引用证据，先把未授权候选拦在生成之前。跨租户、提示注入、越权引用与生成成本都要主动验收。 | Apache-2.0，模型/第三方资产另查。 [架构与许可](https://github.com/infiniflow/ragflow/tree/70ed4c9) · [检索契约](https://github.com/infiniflow/ragflow/blob/70ed4c9/internal/agent/runtime/retrieval.go) · [BM25](https://github.com/infiniflow/ragflow/blob/70ed4c9/internal/agentic_rag/tool_search_bm25_chunks.go) |
| Spring AI Alibaba，Java AI 框架 `5d43fd2` | Java 对模型、向量库及工作流做框架适配。知识库检索器构建按索引和过滤表达式限制的向量请求，再合并和过滤候选。 | 复用适配层可减少供应商耦合。表达式过滤只作第一道门，服务层权限、索引版本、模型预算和召回评估由 CampusHub 负责。 | Apache-2.0，向量库及模型许可单独核查。 [架构与许可](https://github.com/alibaba/spring-ai-alibaba/tree/5d43fd2) · [检索器](https://github.com/alibaba/spring-ai-alibaba/blob/5d43fd2/spring-ai-alibaba-admin/spring-ai-alibaba-admin-server-core/src/main/java/com/alibaba/cloud/ai/studio/core/rag/retriever/KnowledgeBaseDocumentRetriever.java) |

## 公开候选人材料

以下均为发布者自述或公开面经。录用状态和个人贡献未做独立背调，不能用来证明上表任一 GitHub 项目过面。

- 字节跳动 27 届提前批一面自述提到校内图书借阅项目，候选人把索引和并发限流作为工程内容。对 CampusHub 的启发是把场景、原始测量、约束和异常恢复说清楚。 [候选人项目自述](https://www.nowcoder.com/feed/main/detail/6d3fcabf6a144fbe8635fb9d889be555)
- 字节后端日常实习作者自述获 OC，复盘过缓存击穿、Redis 持久化、消息积压和重复消费。内容适合作为面试追问，无法据此推导候选人真实压测规模。 [个人实习复盘](https://www.nowcoder.com/feed/main/detail/c8a5490c030240408a0990da52e370e6)
- 小红书 Java 后端一面复盘以项目切入，追问库存竞争、慢 SQL、消息乱序与事务代理。对 CampusHub 更贴近的追问是上传完成幂等、旧索引越权和写入失败后的恢复。 [候选人复盘](https://www.nowcoder.com/feed/main/detail/fa666a924f03488ba4e932c79ededc98)
- 小红书后端实习自述获 offer，复盘强调项目与分布式场景，涉及索引列和 Redis 数据结构。用它设计项目问答，不能当作技术方案或性能的证据。 [候选人原帖](https://www.nowcoder.com/feed/main/detail/25e8d4a18bbf4bcba4521c24fc9efd13)

## 当前项目许可核对

- 仓库目前无根 `LICENSE`，README 未声明开源许可。本轮的业务代码和测试是现有项目增量实现，参考仓库仅记录链接与设计。 [原仓库说明](../../README.md)
- 隔离构建的 Maven POM 和制品载明 Spring Boot、Spring Data Redis、Spring Security、Redisson、MyBatis Starter、JJWT 为 Apache-2.0。MySQL Connector/J `9.7.0` 为 GPLv2 with Universal FOSS Exception v1.0，Lombok `1.18.46` 为 MIT。
- 本地安装包声明 Vue、Vue Router、Element Plus、Axios 为 MIT，`pdfjs-dist` 为 Apache-2.0，`spark-md5` 可选 WTFPL 或 MIT。本轮复用现有依赖，测试工具使用本机既有 Redis 和下载的 JMeter，不往项目制品添加依赖。镜像或应用对外分发前按实际版本复核传递依赖、随包声明和第三方资产。

[技术决策](TECHNICAL_DECISIONS.md) · [现有实现审查](REVIEW_REPORT.md)
