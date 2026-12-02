# CampusHub 校园资料共享与检索平台

CampusHub 帮助学生集中管理课件、笔记和实验资料。用户可以上传资料供管理员审核，审核通过后可公开检索。个人与团队空间提供独立的访问权限，活动模块支持限量资料或名额的异步领取。

**Java 17 · Spring Boot 3.5 · MyBatis · MySQL 8 · Redis · Vue 3 · TypeScript**

[快速启动](#快速启动) · [功能一览](#功能一览) · [后端实现](#值得阅读的后端实现) · [项目结构](#项目结构) · [部署上线](#部署上线) · [测试与文档](#测试与构建)

## 功能一览

| 模块 | 当前能力 |
| --- | --- |
| 资料与审核 | 文件去重和授权秒传、编辑与删除、拒绝后重提、管理员预览与原件下载、审核流水 |
| 搜索与预览 | 标题、课程等字段检索和搜索建议。支持 PDF、图片、文本预览，DOCX 正文、PPTX 逐页文字、XLSX 工作表及 ZIP、RAR 文件目录 |
| 个人与团队空间 | 个人私有资料、团队邀请和角色管理、空间内检索与下载，退队后撤销旧链接和下载票据的访问权 |
| 下载、收藏与排行 | 滑动窗口限流、一次性下载票据、收藏与取消收藏、自然日／周／月榜和累计总榜 |
| 文件存储与全文检索 | 可配置私有 MinIO、并行分片与断点续传，以及基于 Apache Tika 和 Elasticsearch 的中文正文检索、高亮和相关度排序 |
| 消息中心 | 可启用审核通过、拒绝和下架通知，支持后台重试、死信记录和管理员补发 |
| 限量领取 | 可启用活动发布、免费领取、一人一次、RabbitMQ 异步兑现，以及失败重试和补偿 |

默认启动使用 MySQL、Redis 和本地文件存储。全文检索、MinIO、审核通知和限量领取按需配置。 [可选模块](#部署上线)

## 快速启动

### 1. 准备环境与代码

准备 Java 17 或更高版本、Maven、Node.js 24、MySQL 8 和 Redis。下面的 macOS／Linux 命令也用到 Git 和 OpenSSL。首次克隆时指定当前开发分支，已有本地副本可直接进入仓库根目录。

```bash
git clone --branch codex/limited-claims https://github.com/luluyuxiao/campus-resource-platform.git
cd campus-resource-platform
```

### 2. 初始化数据库

启动本机 MySQL 和 Redis。下面的导入命令用于**首次初始化**。

```bash
mysql -h 127.0.0.1 -P 3306 --default-character-set=utf8mb4 -u root -p < sql/init.sql
redis-cli ping
```

新库提供表结构。已有库先备份并按版本补齐迁移，重点核对 `resource.revision`、`resource.visibility` 和 `team_space_member`。Redis 正常时 `ping` 返回 `PONG`。 [存量数据库升级](docs/07-project-runbook.md#32-已有数据库升级)

需要进入 MySQL 客户端时，执行 `mysql -h 127.0.0.1 -P 3306 -u root -p`，按 `Enter password` 提示输入密码。

### 3. 启动后端

在 macOS 或 Linux 的仓库根目录，从模板创建本地配置。已有 `backend/.env` 可继续编辑。

```bash
if [ ! -e backend/.env ]; then
  (umask 077 && cp -n backend/.env.example backend/.env)
fi
```

在 `backend/.env` 设置 `MYSQL_PASSWORD` 和 `JWT_SECRET`。沿用已有 JWT 密钥，首次使用可运行 `openssl rand -base64 48` 生成。每行使用 Java Properties 格式 `KEY=value`，值直接填写。`backend/.env` 已被 Git 忽略。

已有上传文件时，将原上传根的绝对路径写入 `APP_UPLOAD_STORAGE_PATH`。启用文件备份的环境也应沿用原 `FILE_PROTECTION_BACKUP_PATH`。

限量领取依赖领取数据库表和 RabbitMQ。已有库若缺少领取表，先应用对应迁移。两者就绪后，在同一文件设置 `APP_LIMITED_CLAIMS_ENABLED=true`，此后启动会读取该值。 [领取迁移 SQL](sql/migrations/20261202_limited_claims.sql)

从仓库根目录启动并加载配置。

```bash
SPRING_CONFIG_IMPORT='file:./.env[.properties]' mvn -f backend/pom.xml spring-boot:run
```

Maven 在 `backend/` 运行应用。同名的终端环境变量优先于文件配置。首次切换到文件配置时，可以在新终端启动。

<details>
<summary>用终端变量启动</summary>

先单独执行这一行，在提示处输入 MySQL 密码并回车。

```bash
printf 'MySQL 密码（输入不显示） ' && IFS= read -rs MYSQL_PASSWORD && export MYSQL_PASSWORD && printf '\n'
```

输入完成后，在**同一个终端**运行下面一段。后端通过刚设置的 `MYSQL_PASSWORD` 连接数据库。

```bash
export MYSQL_USERNAME="${MYSQL_USERNAME:-root}"
export JWT_SECRET="${JWT_SECRET:-$(openssl rand -base64 48)}"

repo_root="$(pwd -P)"
upload_dir="$repo_root/backend/data/user-uploads"
backup_dir="$repo_root/backend/data/file-backups"
legacy_data="$repo_root/campus-resource-platform/data"
if [ -d "$legacy_data/user-uploads" ]; then
  upload_dir="$legacy_data/user-uploads"
fi
if [ -d "$legacy_data/file-backups" ]; then
  backup_dir="$legacy_data/file-backups"
fi
export APP_UPLOAD_STORAGE_PATH="${APP_UPLOAD_STORAGE_PATH:-$upload_dir}"
export FILE_PROTECTION_BACKUP_PATH="${FILE_PROTECTION_BACKUP_PATH:-$backup_dir}"

mvn -f backend/pom.xml spring-boot:run
```

</details>

自定义数据库和 Redis 连接可通过环境变量设置。Windows 可进入 `backend/` 执行 `.\mvnw.cmd spring-boot:run`。 [应用配置](backend/src/main/resources/application.yaml) · [PowerShell 示例](docs/07-project-runbook.md#5-启动-spring-boot-后端)

后端启动后，另开终端用就绪接口验证 MySQL、Redis 和文件存储。

```bash
curl -fsS http://127.0.0.1:8080/api/v1/health/readiness
```

### 4. 启动前端

在另一个终端进入仓库根目录，然后安装依赖并启动前端。

```bash
cd frontend
npm ci
npm run dev
```

打开 Vite 终端显示的地址，默认是 [http://127.0.0.1:5173](http://127.0.0.1:5173)。本地前端默认把 `/api` 请求代理到 `127.0.0.1:8080`。 [前端环境变量](frontend/.env.example)

### 5. 演示上传到下载

新库先注册普通账号和本地演示管理员账号，然后在本地演示库中替换下面的账号占位符并执行 SQL。

```sql
USE campus_resource_platform;

UPDATE `user` SET role = 2 WHERE username = '<本地演示管理员账号>';

INSERT INTO category (parent_id, category_name, sort_order, status)
SELECT 0, '课程资料', 1, 1
WHERE NOT EXISTS (
    SELECT 1 FROM category WHERE parent_id = 0 AND category_name = '课程资料'
);
```

管理员账号重新登录后，普通用户上传文件并提交审核，管理员预览后通过。随后可从搜索结果预览、收藏和下载资料。

### 本地故障排查

| 现象 | 处理方式 |
| --- | --- |
| 8080 端口被占用 | 运行 `lsof -nP -iTCP:8080 -sTCP:LISTEN` 查看 PID。确认是旧后端后，在原终端按 `Ctrl+C`，或向该 PID 发送 `kill -TERM` |
| 后端改用 8081 | 运行 `SERVER_PORT=8081 mvn -f backend/pom.xml spring-boot:run`，将就绪检查端口改为 8081，再到 `frontend/` 用 `VITE_API_PROXY_TARGET=http://127.0.0.1:8081 npm run dev` 重启前端 |
| Maven 找不到 `spring-boot` 插件 | 在仓库根目录用 `mvn -f backend/pom.xml spring-boot:run`，或进入 `backend/` 运行 Maven Wrapper |
| MySQL 报 `revision`、`visibility` 或 `team_space_member` 缺失 | 核对 `MYSQL_URL` 实际连接的库，再补齐对应迁移。 [升级说明](docs/07-project-runbook.md#32-已有数据库升级) |

## 业务与架构

```mermaid
flowchart LR
    User["学生和管理员"] --> Web["Vue 前端"]
    Web --> API["Spring Boot API"]
    API --> MySQL[("MySQL 业务数据和待投递任务")]
    API --> Redis[("Redis 会话、限流、排行和领取预扣")]
    API --> Files["本地文件或 MinIO"]
    API -.-> RabbitMQ["RabbitMQ 异步投递"]
    RabbitMQ --> Worker["后端任务消费者"]
    Worker --> MySQL
    Worker --> Tika["Apache Tika 正文提取"]
    Worker --> Elasticsearch[("Elasticsearch 全文索引")]
    API -.-> Elasticsearch
```

后端按 Controller、Service、Mapper 分层。MySQL 保存资料状态、成员关系和领取记录，Redis 承担缓存、计数和限流等高频操作。RabbitMQ、Tika 和 Elasticsearch 随业务开关启用。 [总体架构](docs/campushub/SYSTEM_DESIGN.md)

## 值得阅读的后端实现

| 场景 | 关键设计 | 源码入口 |
| --- | --- | --- |
| 同一文件重复上传 | MD5 与文件大小约束物理文件，用户授权决定能否复用 | [FileServiceImpl](backend/src/main/java/com/john/campus/service/impl/FileServiceImpl.java) |
| 审核、编辑与下架 | 条件更新和资料版本控制并发，审核流水事务提交，缓存按当前版本验证 | [AuditServiceImpl](backend/src/main/java/com/john/campus/service/impl/AuditServiceImpl.java) · [详情缓存](backend/src/main/java/com/john/campus/service/impl/ResourceDetailCacheServiceImpl.java) |
| 限流与下载计数 | ZSet 与 Lua 执行滑动限流，Redis 在签发票据时原子去重与计数，HSCAN 分批同步，MySQL 按批次幂等累加 | [DownloadServiceImpl](backend/src/main/java/com/john/campus/service/impl/DownloadServiceImpl.java) · [增量同步](backend/src/main/java/com/john/campus/service/impl/DownloadDeltaSyncServiceImpl.java) |
| 全文索引延迟 | 事务内登记索引任务，Elasticsearch 按版本写入，返回结果和高亮前校验 MySQL 当前可见性 | [SearchIndexJobs](backend/src/main/java/com/john/campus/search/SearchIndexJobs.java) · [全文检索设计](docs/campushub/FULL_TEXT_SEARCH.md) |
| 并发领取与补偿 | Redis Lua 预扣，MySQL 条件更新与唯一键兜底，待投递记录驱动重试，消费提交后确认 | [ClaimGate](backend/src/main/java/com/john/campus/claim/ClaimGate.java) · [ClaimPersistence](backend/src/main/java/com/john/campus/claim/ClaimPersistence.java) |

## 项目结构

```text
backend/            Spring Boot、MyBatis、Maven Wrapper 和后端测试
frontend/           Vue 前端及组件测试
sql/                初始化脚本与存量迁移
deploy/             Docker Compose、Nginx 和部署脚本
scripts/            本地备份、恢复和测试数据脚本
tests/performance/   压测工具与验证脚本
docs/               架构、API、数据库设计、运行手册及验收记录
```

## 部署上线

Docker Compose 以 `backend/` 和 `frontend/` 为镜像构建上下文。首次部署从 `deploy/.env.example` 复制环境模板并填写独立凭据，已有部署沿用原环境文件和数据卷。镜像交付、HTTPS 与恢复流程见部署手册。 [Docker Compose 配置](deploy/docker-compose.yml) · [部署运行手册](deploy/README.md)

| 可选模块 | 运行依赖 | 配置入口 |
| --- | --- | --- |
| 分片上传与对象存储 | MinIO | [对象存储和断点续传](docs/campushub/OBJECT_STORAGE.md) |
| 全文检索与管理员索引运维 | RabbitMQ、Apache Tika、Elasticsearch | [全文检索](docs/campushub/FULL_TEXT_SEARCH.md) · [索引运维](docs/campushub/SEARCH_INDEX_OPERATIONS.md) |
| 审核通知 | MySQL 本地投递或 RabbitMQ | [审核通知](docs/campushub/AUDIT_NOTIFICATIONS.md) |
| 限量资源领取 | RabbitMQ | [限量领取](docs/campushub/LIMITED_CLAIMS.md) |

## 测试与构建

| 验证内容 | 运行方式 |
| --- | --- |
| 后端测试和打包 | 在仓库根目录运行 `mvn -f backend/pom.xml clean verify` |
| 前端测试和构建 | 在 `frontend/` 安装依赖后运行 `npm run test:unit` 和 `npm run build` |
| 压测与 Redis 校验 | 按说明准备独立数据和依赖。 [压测工具](tests/performance/README.md) |

后端的审核和空间测试分别使用独立 MySQL 测试库，通过 `MYSQL_TEST_URL`、`MYSQL_SPACE_TEST_URL`、`MYSQL_TEST_USERNAME` 和 `MYSQL_TEST_PASSWORD` 配置。领取专项另需独立的 `MYSQL_CLAIM_TEST_URL` 和 `CLAIM_TEST_REDIS_PORT`。目录重构验收记录了后端 394 项、前端 143 项和压测工具 46 项通过。 [验收记录](docs/CURRENT_STATUS.md#仓库目录整理2026-12-02) · [故障验证](docs/campushub/TEST_REPORT.md)

## 文档与项目来源

- [本地运行手册](docs/07-project-runbook.md) · [API 参考](docs/api/api-reference.md) · [Postman 集合](docs/api/postman/campus-resource-platform.postman_collection.json)
- [数据库设计](docs/database/database-design.md) · [数据库变更记录](docs/database/database-change-log.md) · [Redis 设计](docs/05-redis-design.md)
- [性能基准与复跑方法](docs/campushub/BENCHMARK_REPORT.md) · [项目演进路线](docs/campushub/PROJECT_ROADMAP.md) · [面试复盘](docs/interview/README.md) · [文档索引](docs/README.md)

基础项目由 clear48 设计与开发。原项目公开网站已停止维护，当前版本通过本地启动或自建部署使用。仓库未提供根 `LICENSE`，第三方参考和依赖许可见记录。 [上游项目](https://github.com/clear48/campus-resource-platform) · [参考项目与许可](docs/campushub/REFERENCE_PROJECTS.md)
