# CampusHub 简历项目描述

此稿仅描述已核对代码的项目内容。本机预期的简历文本 `.local/interview/resume.txt` 在此次检查中不可读，因此未做个人经历、求职方向细化或整份简历适配。提供可读版本后可按实际职责压缩表述。

**CampusHub 校园资料共享与检索平台｜Java 后端项目**

基于 Spring Boot、MyBatis、MySQL、Redis 与 Vue，实现资料上传、审核、公开检索、下载和收藏。围绕多用户文件复用、审核并发和下载统计一致性补充工程验证。

- 通过文件内容去重与用户文件授权约束分离物理存储与业务使用。为审核、编辑和删除建立版本条件更新，公开详情从 MySQL 检查资料状态与版本，再读取 Redis 缓存。
- 使用 Redis 滑动窗口与一次性下载票据控制消费。通过 UUID 增量隔离、MySQL 唯一明细和提交后确认实现可重试同步，将同步读取从整组 Hash 调整为 HSCAN 单轮受限扫描。
- 在隔离 MySQL/Redis 上验证编辑审核竞争、收藏恢复、下载同步和故障路径。以 JMeter 记录本地搜索及热点详情基线，保留命令、数据规模与分位延迟。

[现有功能证据](../test/2026-11-28-resource-lifecycle-report.md) · [本轮测试](TEST_REPORT.md) · [基准报告](BENCHMARK_REPORT.md)
