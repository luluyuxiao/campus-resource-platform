# 私有 MinIO 与存量本地文件

已授权的用户可沿用 MD5 预检。完整上传后的跨账号去重会流式核对候选文件与本次文件的字节。授权事务锁定仍然可用的文件行，新增用户文件授权才增加计数。`ref_count` 含有历史累计值，资料逻辑删除或替换仍保留可复用授权和历史引用。 [去重验收](TEST_REPORT.md#上传去重与授权幂等)

## 请求与数据

文件上传、预检、资料审核和下载沿用已有页面及 API。`FileServiceImpl` 校验内容、计算 MD5、按 `(file_md5, file_size)` 查去重，再通过 `FileStorageServiceImpl` 写本地或 MinIO。若写入 MinIO，`file_info.storage_type=2`，`storage_path` 保存随机对象 Key。既有 `storage_type=1` 的绝对路径继续读取。本切片沿用现有表和唯一键。只有持有文件引用权的用户才可在预检拿到 ID，首次复用其他人的文件仍需真实上传并由服务端校验内容。

审核与下载在原有角色、资源状态、文件归属和票据规则内按类型取流。对象桶保持私有，网页通过 Spring 接口获取字节，不下发桶凭据、URL 或对象 Key。MinIO 可用性先做 `stat` 与大小核对，再流式 `GET`。客户端连接超时 2 秒、读写超时各 15 秒，针对各自 I/O 阶段。对象缺失或不可用返回 `50301`，已有本地文件继续按本地路径处理。在线副本和巡检仍由已有本地保护任务执行。

对象上传在 MySQL 事务之外。数据库只在写入成功后登记文件与引用权。普通上传沿用单请求 50 MiB，上层分片上传见下节。

## 浏览器分片上传

先对应用库执行 `sql/migrations/20261128_file_upload_session.sql`，然后使用同一 MySQL 和 MinIO 私有桶，配置 `APP_MINIO_ENABLED=true`、`APP_MINIO_WRITE_ENABLED=true` 和 `APP_UPLOAD_CHUNKS_ENABLED=true`。应用启动时检查迁移表。已有本地文件仍按表中的存储类型读取。Docker Compose 读取上述开关，示例配置默认关闭分片。

浏览器在 HTTPS 或 localhost 下为 8 MiB 及以上文件尝试分片。每片 5 MiB，最多三个并行请求，逻辑文件上限 256 MiB。ZIP、Office 等格式仍执行既有类型和容器安全限制。普通 HTTP 上不超过 50 MiB 的文件保留单请求路径。分片清单含有全文件 MD5 和每段 SHA-256，重选内容与文件名相同的文件可恢复服务端进度。超时和暂时失败可重试，暂停保留分片，取消关闭未进入合并的会话。

MySQL 记录会话、固定分片摘要和每一次完成令牌。MinIO 暂存键由会话与分片编号生成，未经过对应 SHA-256 核验的请求不能覆盖。完成时在短事务里冻结分片清单，事务外合并并再次核对每片 SHA-256、整件 MD5 和格式。分片合并使用上传目录内独立的 `.chunk-assembly` 目录，每实例最多并发两次。完成后，`file_info`、授权及会话完成结果在同一事务发布。失败重试可更换过期完成令牌，迟到执行者的提交会被拒绝。

开放会话保留 24 小时。清理任务重复对账终态会话的暂存分片和未登记的候选对象，同时识别本机失效完成尝试留下的合并文件。已登记的对象标为保留。暂存与未登记候选在清理后经过 24 小时重新具备对账资格，以处理旧请求的迟到写入。积压会影响实际清理时间。历史正式文件需另行核对资料、授权和备份的引用。部署可在确认桶生命周期仅匹配 `upload-staging/` 后增加独立过期规则，MinIO 版本控制与底层未完成 multipart 的保留规则需单独核对。

回退时关闭 `APP_UPLOAD_CHUNKS_ENABLED`，保留新增表和用户数据。已登记的 MinIO 文件继续需要 `APP_MINIO_ENABLED=true` 和原有桶配置。停用分片也会暂停本模块清理，应用侧重启清理前保留会话数据和对象。 [接口](../api/api-reference.md#分片上传) · [验收](TEST_REPORT.md#浏览器分片上传)

## 启用与复验

1. 准备经修复且受支持的 MinIO 服务端，或可核查安全补丁的构建。Compose 可用固定的 `CAMPUSHUB_MINIO_IMAGE` 启动 `minio` 服务，绑定本机 `19000`。项目兼容性测试使用的社区标签 `RELEASE.2025-10-15T17-29-55Z` 受官方高危公告影响，限定在 loopback 与合成数据测试。 [官方安全公告一](https://github.com/minio/minio/security/advisories/GHSA-hv4r-mvr4-25vw) · [官方安全公告二](https://github.com/minio/minio/security/advisories/GHSA-9c4q-hq6p-c237) · [Compose 配置](../../deploy/docker-compose.minio.yml)
2. 管理账号创建 `campushub-documents` 桶并保持匿名访问禁止。为应用创建单独身份，套用只允许该桶和对象操作的策略。若改桶名，同时修改策略 ARN。应用账号需支持 SDK 的区域查询、对象读写和失败时中止内部 multipart。 [桶级应用策略](../../deploy/minio/app-policy.json)
3. 通过本地环境或部署 Secret 设置 `APP_MINIO_ENABLED=true`、`APP_MINIO_ENDPOINT`、`APP_MINIO_BUCKET`、`APP_MINIO_ACCESS_KEY`、`APP_MINIO_SECRET_KEY`。本机后端可使用 `http://127.0.0.1:19000`，同一 Compose 私网中可使用 `http://minio:9000`。对象存储可访问性用应用身份实测，现有 readiness 仍探测本地存储。
4. 先用应用身份核对桶的私有性及对象读、写、删除，再在隔离验证环境或维护窗口设置 `APP_MINIO_WRITE_ENABLED=true`，通过现有页面走完上传、审核和下载。可用下方命令启动合并配置中的对象服务。

```bash
docker compose --env-file deploy/.env \
  -f deploy/docker-compose.yml -f deploy/docker-compose.minio.yml up -d minio
```

默认两个开关均为 `false`。切回本地写入时保留 `APP_MINIO_ENABLED=true` 及原桶配置。若需退回只支持本地文件的旧包，先受控复制已有 MinIO 对象到本地，逐个核对摘要和大小，再更新对应存储记录。现有 MySQL、Redis 和本地目录联合备份应另行配套对象桶备份和独立恢复。 [数据保护范围](../LOCAL-DATA-PROTECTION.md)

MinIO Java SDK `9.0.4` 与 OkHttp JVM `5.5.1` 使用 Apache-2.0，SDK 所需 Kotlin 运行时兼容版本为 `2.1.21`。对象存储服务端是单独运行的 MinIO 社区软件，对应 AGPLv3。新的依赖用于 S3 请求签名、流式传输和标准错误处理。 [SDK 制品](https://central.sonatype.com/artifact/io.minio/minio/9.0.4) · [MinIO 服务端许可](https://github.com/minio/minio/blob/RELEASE.2025-10-15T17-29-55Z/LICENSE)
