# CampusHub 性能基准

## 实验条件

日期 2026-11-28。基线代码 `ac15f7d`，Apple Silicon arm64，10 个物理核心，24 GiB，macOS 15.7.3，JDK 21.0.9，MySQL 8.0.44，Redis 8.4.0，JMeter 5.6.3。单机上部署服务、存储和发压器。后端 JVM `-Xms256m -Xmx768m`，发压器 `-Xms128m -Xmx512m`。数据通过项目现有 API 准备 100 份合成资料，80 份已通过，12 个普通用户和 1 个管理员。业务库与日常上传目录未作为测试目标。

JMeter 使用项目 `tests/performance/run.py` 和原生 HTTP JMX。两场景各 8 线程，25 秒运行、5 秒升压，统计剔除前 7 秒。普通搜索按现有计划轮询关键词、分类等输入。热点详情轮次在独立证据配置中将同一数据库的选取集合收敛为一个公开资料 ID。根据实际 JTL 的稳态窗口计算吞吐，运行截至时在途请求可能延展该窗口。HTTP 200 与 `code=0` 均通过断言。

## HTTP 基线与回归

| 版本与场景 | 稳态样本 | 成功请求/秒 | P50 / P95 / P99 毫秒 | 错误率 |
| --- | ---: | ---: | --- | ---: |
| `ac15f7d` 普通搜索 | 2408 | 124.631 | 3 / 385 / 1074 | 0% |
| `ac15f7d` 单热点详情 | 2374 | 124.685 | 1 / 406 / 1169 | 0% |
| HSCAN 版普通搜索 | 2682 | 141.605 | 3 / 379 / 811 | 0% |
| HSCAN 版单热点详情 | 2046 | 104.510 | 2 / 480 / 1094 | 0% |

四轮都通过业务断言。先测基线再重启后端换包，复用同一个隔离 Redis、数据库和数据集，分别剔除前 7 秒。两版本 JVM 和缓存预热分布可能不同，且 HTTP 场景没有制造下载同步积压。结果仅用作低并发回归基线，尚不能判断系统容量或将 RPS 变化归因于 HSCAN。

## Redis 响应对比

对相同字段分布和数据量交替运行旧 `HGETALL` 与新的一轮 `HSCAN` 读取，单轮检查预算 500 个字段。`bench_download_hash.py` 每次创建私有 Unix Socket Redis，配置无持久化且不监听网络端口。每种读取预热一次，然后交替测 9 次，取中位数。客户端耗时包括本地读取和 Python RESP 解析。该实验未测 JVM Heap、DB 更新或整批排空速度。

| Hash 字段数 | HGETALL 响应字节 / 实际字段 | HSCAN 响应字节 / 实际字段 | 读耗时中位数 毫秒，旧 / 新 |
| ---: | --- | --- | --- |
| 100 | 1,498 / 100 | 1,509 / 100 | 0.068 / 0.069 |
| 10,000 | 168,902 / 10,000 | 8,458 / 500 | 5.964 / 0.374 |
| 100,000 | 1,788,904 / 100,000 | 8,967 / 500 | 60.900 / 0.421 |

100 字段时 Redis 的紧凑编码返回整组成员，HSCAN 响应略大。大 Hash 一轮读取的响应缩小，未据此推断接口 QPS 或全批完成时间。Redis 的 COUNT 只是提示，实际返回数可高于它。 [Redis 扫描语义](https://redis.io/docs/latest/commands/scan/)

## 复跑与证据

```bash
python3 tests/performance/bench_download_hash.py --fields 100 10000 100000 --batch-size 500 --runs 9
python3 tests/performance/run.py --context PATH_TO_ISOLATED_CONTEXT \
  --jmeter-home PATH_TO_JMETER --plan PATH_TO_JMX --name phase0-search \
  --scenario search --threads 8 --duration 25 --ramp 5 --exclude 7
```

固定 JMX SHA-256 为 `308e8ddd9c8e53998816eb4abf39a27a7d83dda9884269413ad38b1170681f3b`。

| JTL | SHA-256 |
| --- | --- |
| 基线普通搜索 | `17282e4fa1eb49aecedaa24552d3429cb80c4ea8fa26e5d1374bc5f86290e760` |
| 基线单热点详情 | `3762e5bef3794ce7953d90d3f5588367ee1a57a4aeecf805795f118ba69489d7` |
| HSCAN 版普通搜索 | `db26c725f89feb94c595c1874c26fa160499b0f6666a5e855dd3db25ec465a0d` |
| HSCAN 版单热点详情 | `15d14268279430b97e72332c5a4afb2e2102f87899f56a9f64a19a51817d234c` |

本地证据留在 Git 忽略目录 `tmp/campushub-phase0-20261128/`，包括 JMX、JTL、汇总 JSON、Redis 响应统计与重启对账。

队列积压、上传吞吐、Redis 命中率、JVM 峰值、数据库连接池、Elasticsearch、Feed 及 RAG 指标各自到阶段验收时采样。 [路线图](PROJECT_ROADMAP.md)

## Phase 1 下载计数 Redis 路径对照

2026-11-28，沿用上文机器和 Redis 8.4.0。专用 Redis Unix socket 单连接，脚本提前加载，每个场景先预热 100 次，再按交替顺序各执行 5 轮，每轮 2,000 次。首次场景使用唯一去重键，重复场景使用相同的有效标记。每轮核对增量后删除合成键。下表按每轮指标取中位数，耗时含 Redis 往返与 Python RESP 解析。

| 场景 | 旧版网络命令 → Lua 网络命令 | P50 微秒，旧 → 新 | P95 微秒，旧 → 新 |
| --- | --- | --- | --- |
| 首次计数 | 2 → 1 | 20.29 → 12.50 | 29.79 → 24.96 |
| 已去重 | 1 → 1 | 10.46 → 10.67 | 14.29 → 16.29 |

首次少一次 Redis 往返，重复场景的 P95 略高。数据只覆盖单机串行计数路径，应用接口容量仍按包含限流、数据库和文件传输的独立压测评估。

```bash
python3 tests/performance/bench_download_count.py --operations 2000 --runs 5
```

运行证据留在 Git 忽略目录 `tmp/campushub-phase1-20261128/`。 [故障与并发测试](TEST_REPORT.md#phase-1-下载计数原子化)

## 详情缓存修复并发对照

两个打包版本依次在同一隔离服务上接受 12 路并发公开详情请求。读取时 Redis 留有 revision 1，MySQL 已重新发布 revision 3。测试视图在完整详情读取中注入 350 毫秒延迟，按 SQL digest 统计全量查询，按合成详情 Key 的 Redis 通知统计写入。延迟为故障注入场景观测，不是正常流量分位。

| 版本 | 成功请求 | 完整 MySQL 查询 | 详情缓存写入 | P50 毫秒 | 最大毫秒 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 修复前 | 12 | 11 | 12 | 388.80 | 742.75 |
| 修复后 | 12 | 1 | 1 | 404.05 | 417.00 |

另一次运行观察到旧版完整查询 12 次，新版 1 次。该轮只用来对照查询，详情写入数量采用上表的 Key 级通知。原始记录留在 `tmp/campushub-cache-repair-20261128/`。 [修复测试](TEST_REPORT.md#详情缓存版本补偿)
