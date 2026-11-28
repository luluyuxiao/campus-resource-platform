# 私有 MinIO 与存量本地文件

已授权的用户可沿用 MD5 预检。完整上传后的跨账号去重会流式核对候选文件与本次文件的字节。授权事务锁定仍然可用的文件行，新增用户文件授权才增加计数。`ref_count` 含有历史累计值，资料逻辑删除或替换仍保留可复用授权和历史引用。 [去重验收](TEST_REPORT.md#上传去重与授权幂等)

## 请求与数据

文件上传、预检、资料审核和下载沿用已有页面及 API。`FileServiceImpl` 校验内容、计算 MD5、按 `(file_md5, file_size)` 查去重，再通过 `FileStorageServiceImpl` 写本地或 MinIO。若写入 MinIO，`file_info.storage_type=2`，`storage_path` 保存随机对象 Key。既有 `storage_type=1` 的绝对路径继续读取。本切片沿用现有表和唯一键。只有持有文件引用权的用户才可在预检拿到 ID，首次复用其他人的文件仍需真实上传并由服务端校验内容。

审核与下载在原有角色、资源状态、文件归属和票据规则内按类型取流。对象桶保持私有，网页通过 Spring 接口获取字节，不下发桶凭据、URL 或对象 Key。MinIO 可用性先做 `stat` 与大小核对，再流式 `GET`。客户端连接超时 2 秒、读写超时各 15 秒，针对各自 I/O 阶段。对象缺失或不可用返回 `50301`，已有本地文件继续按本地路径处理。在线副本和巡检仍由已有本地保护任务执行。

对象上传在 MySQL 事务之外；数据库只在写入成功后登记文件与引用权。唯一索引竞争出现已登记的不同对象时，仅清理本次生成的对象。提交结果不明时保留字节并记录存储类型和文件名供对账。分片上传会话、断点续传及延迟回收列在下一切片，当前沿用单请求 50 MiB 业务上限。SDK 大于单个 S3 分段时可自行用 S3 multipart，但浏览器仍发一个请求。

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
