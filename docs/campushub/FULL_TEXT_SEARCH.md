# 资料全文检索

公开搜索保留原接口。启用全文功能后，带关键词的查询匹配标题、简介、课程、标签和正文。默认按相关度排序，仍可选创建时间、下载量、收藏量和热度。无关键词、管理页或指定 `metadataOnly=true` 时沿用 MySQL 检索。Elasticsearch 无命中或不可用时可继续使用 MySQL 元数据搜索，正文命中依赖索引。

## 生命周期与权限

- 审核通过、拒绝、下架、上传者编辑和删除资料时，新的 revision 和待索引任务在同一 MySQL 事务提交。正文字节经现有文件存储与文件可用性校验读取。RabbitMQ 传递资料 ID 和 revision，投递等待确认，消费成功写完索引后确认消息。失败任务按退避自动重投，RabbitMQ 诊断队列留存异常消息。
- 同一资料 ID 在索引中只有一个投影。Elasticsearch 外部版本等于 MySQL revision 加一。未公开状态写入仅含 ID、revision 和公开标志的墓碑文档，晚到的旧任务无法覆盖高版本。解析后再复核源版本，避免新版本标题和旧版本正文混用。写入要求访问受控别名，索引丢失时只有显式创建流程能带着 SmartCN 映射建新索引。 [Elasticsearch 索引 API](https://www.elastic.co/docs/api/doc/elasticsearch/operation/operation-index)
- Elasticsearch 提供候选。应用从 MySQL 批量查询，确认每条仍审核通过且 revision 一致后才读取该条的高亮并组装响应。资料状态变更使旧索引立即失去公开资格，实际索引随后更新。结果、分页和总数取自通过校验的候选，响应禁止 HTTP 缓存。浏览器逐段渲染文字和 `mark`，保留原来的预览版本校验。

## 解析与查询预算

- Apache Tika 3.4 作为独立服务运行，只收到受支持的 PDF、Word、PowerPoint、文本。应用只提交 25 MiB 内的文件，最多读取 240,000 字节提取结果。部署使用最小镜像、独立无出口网络、只读文件系统和限量临时空间，服务端设置 18 秒任务预算，解析请求跳过嵌入对象。容器级内存限制控制解析进程，扫描件 OCR 不在此版本。超出大小或无法解析的文档仍可搜索公开元数据。 [Tika 安全模型](https://tika.apache.org/security-model.html)
- SmartCN 匹配中文和中英混合文本。相近字段采用不同权重，正文高亮以片段展示。每次查询最多检查相关度最高的 500 个候选，对 Elasticsearch 请求配置搜索超时和连接、读取超时。分页总数为本次已验证候选数。课程、标签、分类和类型筛选也在取候选前执行。 [SmartCN](https://www.elastic.co/docs/reference/elasticsearch/plugins/analysis-smartcn)
- Elasticsearch 默认分发包采用 Elastic License。Tika 为 Apache-2.0。本仓库仅记录配置和调用代码。 [Elastic 许可](https://www.elastic.co/licensing/elastic-license) · [Apache 许可](https://www.apache.org/licenses/LICENSE-2.0)

## 启用、恢复和回退

1. 对应用库执行 `sql/migrations/20261129_resource_search.sql`。新库由 `sql/init.sql` 初始化。迁移只新增任务和索引代际记录。
2. 部署 RabbitMQ 和搜索扩展，设置 `APP_FULL_TEXT_ENABLED=true` 与 Elasticsearch 专用凭据。内置 Compose 的 Tika 与 Elasticsearch 不发布主机端口。跨主机接入要使用受控网络和加密通道。为已部署集群配置仅访问目标别名和它的 `-data` 索引的 API Key，使用安装了同版本 SmartCN 的节点。容器和其他服务的资源预算要一并核对。
3. 所有实例应使用相同的开关、MySQL、RabbitMQ vhost 和 Elasticsearch 目标。新旧实例交替时，在切换开关期间暂停资料变更，避免旧实例在回填游标走过后漏登记。应用按主键分批补录已有资料。索引 UUID 变化时，同一 MySQL 事务将已有任务重新排队，消费完成也校验当时的 UUID。恢复期间可使用 MySQL 元数据检索。
4. 关闭 `APP_FULL_TEXT_ENABLED` 回退到原搜索。保留新增表和索引卷。重新启用时统一重启应用并回扫存量。若从快照恢复同 UUID 的旧内容，先停止全文实例并由运维将单行 `resource_search_generation.index_uuid` 置空，再启动实例补投。

 [接口与返回字段](../api/api-reference.md) · [测试报告](TEST_REPORT.md)

管理员可查看索引积压、失败分类与探测时间，并对等待中的单条任务提前调度。 [索引运维](SEARCH_INDEX_OPERATIONS.md)

## 搜索建议与自动补全

首页和搜索页在输入至少两个字符后防抖请求建议，支持点选、方向键与 Enter，Escape 可收起。中文输入法组词期间暂停请求与提交。输入更新、清空、失焦或卸载会取消旧请求，已发出的迟到响应也不会写回。建议服务失败时可以继续手动搜索。 [WAI-ARIA Combobox 模式](https://www.w3.org/WAI/ARIA/apg/patterns/combobox/)

建议接口匿名开放，每次查询直接读取 MySQL 当前公开资料的标题和课程名。标题和课程名分别使用状态和前缀范围，去重后返回。每支查询和最终列表均有 20 条的最大上限，应用为建议查询设置 1 秒的 SQL 超时。建议只依赖当前发布状态，Elasticsearch 延迟、重建或停机均无法带回旧标题和课程。服务端不会通过索引正文、摘要、非公开元数据或热词生成建议。未来引入私有或团队资料时，应先把同一个公开可见性规则扩展到建议和公开搜索。

上线前对存量库执行 `sql/migrations/20261129_search_suggestions.sql`，新库的 `sql/init.sql` 已内置两个复合索引。回退应用时可保留这两个索引，无需更新索引任务或重建 Elasticsearch。确需撤回索引时，仅删除本次新增的 `idx_resource_status_title` 和 `idx_resource_status_course`。 [接口契约](../api/api-reference.md#102-获取搜索建议)
