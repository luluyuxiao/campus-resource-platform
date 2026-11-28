# 资料生命周期第一阶段验收

验收日为 2026-11-28，基线提交为 `3b6b699`。服务联调使用独立目录和回环监听的 MySQL 8.0.44、Redis 8.4.0、Spring Boot 与 Nginx 1.31.0 配置副本。Java 21 按项目配置编译到 Java 17，前端使用 Node 26。数据为临时注册用户和自制 PDF，未使用日常数据库或文件。

## 执行结果

| 检查 | 命令或操作 | 实际结果 |
| --- | --- | --- |
| 后端 | 在内层工程运行 `mvn -B clean verify`，为 MySQL 集成测试指定单独 `MYSQL_TEST_URL` | 268 通过，0 失败、0 错误、0 跳过，Spring Boot JAR 打包成功。 |
| 前端 | 从 `frontend` 运行 `NODE_OPTIONS=--no-experimental-webstorage npm run test:unit` 和 `npm run build` | 33 个文件的 103 项通过，TypeScript 与 Vite 生产构建通过。现有应用入口仍触发 Vite 分块体积提示。 |
| MySQL 并发 | `AuditServiceDatabaseIntegrationTest` | 编辑和审核争抢同一版本时只提交一方。8 线程恢复同一收藏均成功，数据库只增加一次计数，另一条历史收藏仍可查到。 |
| 数据库升降级 | 基线初始化脚本加一条历史拒绝资料，再执行 `20261128_resource_revision.sql`，单独验证版本列导出与恢复 | 业务标题和状态保留，版本回填为 0。模拟 DDL 回滚和重新加列后，导出的示例版本 4 可恢复。新库初始化用于独立 HTTP 联调。 |
| 真实 HTTP 与 Redis | 注册三类测试账号，上传 PDF，执行审核、文件访问、版本提升、收藏、票据和删除请求 | 非所有者读改和普通用户读待审 PDF 被拒绝。私有编辑响应禁止缓存。未授权文件和活动资料重复文件无法替换，合法替换后管理员读取到新原件。待审期间公开详情、搜索及历史展示均不暴露新版。重审通过后旧下载票据仍失效，新票据可下载原件。逻辑删除重试成功，审核流水保留。 |
| Chrome 与 Nginx | Playwright CLI 驱动本机 Chrome，连接项目静态服务配置的回环副本 | 渲染两页 PDF，中文页面加载 `UniGB-UCS2-H.bcmap`，下载原件与上传 SHA-256 一致。通过页面拒绝后，上传者修改并重提再删除。PDF Worker 响应为 `application/javascript`，许可证路径返回 200。 |
| 前端依赖公告 | `npm ci`、`npm audit --omit=dev`、`npm audit --json` | 更新 Axios、Vue、Vite 及相关传递依赖后，生产依赖审计从 8 项降为 0。完整开发依赖图仍报告 8 项，涉及 Vitest、Happy DOM 和其他开发工具。升级后的锁文件已重新执行全量前端测试、构建和 Chrome 验收。 |

使用 `MYSQL_TEST_URL` 指向自己新建的测试库。MySQL 测试会重建该库的表。Node 26 执行 Vitest 时使用上述参数，由 Happy DOM 提供测试用 `localStorage`。测试复跑可参考 `AuditServiceDatabaseIntegrationTest`、`ResourceServiceImplCacheTest`、`ReviewManagementView.test.ts`、`UploadView.test.ts` 与 `MyUploadsView.test.ts`。

## 独立审查与范围

独立架构审查覆盖基线、第一阶段实现和修订。审查促使预览改为 Canvas、会话监听改为原始标识、限制旧版下架兼容范围、编辑路由按资料挂载，以及将生产 PDF Worker 输出为已映射 JavaScript MIME 的扩展名。后端事务与 ACL 使用隔离数据验证，Nginx 采用本机配置副本。验证 PDF 覆盖两页文字与中文 CMap，其他文件格式提供下载。

上线步骤和回滚条件见数据库变更文档。第二至第四阶段保留在路线图中，本次只采集功能和一致性证据。 [数据库变更](../database/database-change-log.md) · [阶段路线](../project-improvement/05-platform-evolution-roadmap.md)

## 修改与删除交互复验

- 前端新增两条回归，覆盖替换上传失败后重选同一文件，以及删除刷新完成后旧响应晚到。两例均先失败再通过。`NODE_OPTIONS=--no-experimental-webstorage npm run test:unit` 通过 33 个文件、105 项测试，`npm run build` 通过。
- 使用隔离 MySQL、Redis、Spring Boot 和 Vite，浏览器以合成账号在「我的上传」修改标题并提交审核，然后确认删除。列表显示新标题与「已删除」，操作入口消失。数据库记录为 `status=4`、`revision=2`，原附件字节保持原样。
- 非所有者请求编辑表单、修改或删除该测试资料均返回 `40401`。独立复审核对了现有所有者、状态和版本约束，确认旧列表请求不会覆盖最新数据、错误或加载状态。

## 资料预览验收

| 检查 | 操作 | 实际结果 |
| --- | --- | --- |
| 后端 | 隔离 MySQL 下运行 `mvn -B clean verify`，用 `-DargLine=-javaagent:<mockito-core.jar>` 适配本地测试环境 | 300 项通过，0 失败、0 错误、0 跳过，Spring Boot JAR 打包成功。其中预览 Service 和 MVC 测试共 16 项。 |
| 前端 | `NODE_OPTIONS=--no-experimental-webstorage npm run test:unit` 和 `npm run build` | 34 个测试文件、110 项通过，TypeScript 和 Vite 构建通过，保留现有打包体积提示。 |
| 真实 HTTP | 使用隔离 MySQL、Redis、Spring Boot 和合成资料请求两个预览接口 | 游客、他人私有文件、公开未审核文件、缺失或旧版本、不支持格式和已删除文件均返回对应业务错误。待审文本与公开 PDF 的响应字节和源文件一致，成功响应含禁止缓存及沙箱响应头。预览前后 MySQL 下载记录、下载量及 Redis 下载增量一致。 |
| 浏览器 | 在隔离的 Vite 前端从公开资料进入预览并翻页，再从「我的上传」打开待审文本 | 游客进入登录并返回原详情。PDF 渲染两页，其中第二页包含中文，Esc 可关闭。待审文本中的类似 HTML 标签内容按纯文本展示，已删除资料行没有预览入口。 |

独立审查推动将共享限流前移到查库前，统一公开接口对未公开和不存在的响应，关闭时及时取消请求，处理 PDF 和图片渲染失败，并让 UTF-8 截断停在完整字符处。新增测试覆盖过时版本、关闭后迟到响应及会话切换回收 Blob URL。预览复用已有文件存储、PDF.js 和限流规则，本次验收使用本地文件存储。 [接口参考](../api/api-reference.md#资料文件预览)

### 从搜索结果预览

- `NODE_OPTIONS=--no-experimental-webstorage npm run test:unit` 通过 34 个文件的 113 项测试，`npm run build` 通过。搜索页回归覆盖多条结果中所选资料的附件绑定、版本 `0`、查询地址变更后清理预览、登录返回恢复原筛选和页码，以及无效类型和溢出页码。
- 隔离环境浏览器从「微积分」搜索结果点击「登录后预览」，登录回到原搜索结果，点击标题旁的「预览」后在搜索页渲染 PDF 首页。后端沿用已验收的公开预览接口。 [搜索模块](../modules/06-search-development-process.md#搜索结果预览2026-11-28)

## Office 与压缩包格式验收

| 检查 | 实际结果 |
| --- | --- |
| 隔离 MySQL 的 `mvn -B clean verify` | 316 项通过，0 失败、0 错误、0 跳过。打包产物包含 Junrar 8.1.2 和对应许可证。新增回归覆盖 PPTX 放映顺序、XML 上限、DTD、RAR4/5、分卷标识、ZIP 目录边界及旧版资料下载。 |
| `NODE_OPTIONS=--no-experimental-webstorage npm run test:unit` 及 `npm run build` | 34 个文件、120 项通过，生产构建通过。回归覆盖幻灯片翻页、目录文件名纯文本显示、绑定版本的下载和会话关闭后阻止迟到文件被保存。Vite 仍有现有主包体积提示。 |
| HTTP 联调 | 真实上传七份合成样本，经管理员审核后验证 DOCX、PPTX、XLSX、ZIP、RAR4、RAR5 和旧 DOC 下载提示。非所有者和非管理员请求均被拒绝。上传者和公开下载分别取到字节一致的原件。过期版本不产生下载记录，预览与所有者读取原件不增加公开下载量。 |
| 浏览器 | 从搜索页分别验证 Word 正文、PowerPoint 两页翻页、RAR5 中文目录及原件下载按钮。 |

独立审查覆盖权限、下载版本和统计、解析预算、会话关闭及第三方许可，并修复 ZIP 预检与 JDK 解析差异和 RAR 的归档级分卷识别。RAR 样本为独立生成的单文件存储归档，使用 `bsdtar` 另行核对名称与大小。 [接口与格式范围](../api/api-reference.md#资料文件预览)
