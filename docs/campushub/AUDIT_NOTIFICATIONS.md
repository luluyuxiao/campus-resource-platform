# 审核通知与 RabbitMQ

审核通过、拒绝和下架产生面向上传者的站内通知。消息中心保存每次成功审核的资料标题和版本，后续编辑或重提仍能查到原结果。拒绝和下架通知显示原有用户可见原因。通过审批的内部意见保留在管理员审核流水。

## 启用与回退

1. 对应用库执行 `sql/migrations/20261129_audit_notification.sql`。首次初始化从 `sql/init.sql` 建表。迁移只新增表，可以重复执行。
2. 配置所有后端实例的 `APP_AUDIT_NOTIFICATIONS_MODE`。默认 `off`，适合迁移前。设为 `local` 可用 MySQL 在后台直接交付。设为 `rabbitmq` 则启用 Broker 发布与消费。
3. RabbitMQ 可通过基础 Compose 加载 `deploy/docker-compose.rabbitmq.yml`。提供 `RABBITMQ_USERNAME`、`RABBITMQ_PASSWORD` 和专用 `RABBITMQ_VHOST`。接入已部署的 Broker 时只用基础 Compose，额外设置 `RABBITMQ_HOST` 和 `RABBITMQ_PORT`。一个 vhost 对应一个应用库，事件 ID 在该库内唯一。内置 Compose 将 Broker 留在应用私网，跨主机时由部署方配置加密连接和应用专用凭据。
4. 如需连续记录审核，在迁移及全部后端切换完成前暂停审核写入。较早版本或 `off` 实例产生的审核只有审计记录。全部后端切换后再发布包含新导航的前端。

Broker 故障时审核可以继续登记。需要绕开 Broker 时，统一切为 `local`，原待投递记录由同一套任务处理。退回旧版时保留新增表及待投递记录。重新启用后续跑原事件。已进入应用死信的记录从管理员「通知补发」重新排队。长期保留期按业务要求确定，当前迁移和回退均保留消息数据。

## 可靠性边界

- 审核、审计流水与通知登记同一 MySQL 事务提交。通知以审核流水 ID 为主键，以资料 ID 和成功后的 revision 作额外唯一约束。
- MySQL 同一行记录待投递、已交付和死信状态。多实例按到期时间查 16 条候选，单行更新认领，认领失效后可以恢复。每次通知领取的令牌只允许当次发布更新调度，晚到发布确认无法覆盖已交付状态。
- RabbitMQ 消息只携带事件 ID。持久消息发送到持久队列，发布端同时检查 correlated confirm 和 mandatory return。消费端从数据库确认事件并提交交付状态，监听容器在消费方法成功返回后执行 ACK。重复及晚到事件共用同一行。 [RabbitMQ 发布确认与消费 ACK](https://www.rabbitmq.com/docs/confirms) · [Spring AMQP 发布模板](https://docs.spring.io/spring-amqp/reference/amqp/template.html)
- 未确认发布按退避重试。Broker 确认后 120 秒仍无消费状态可补发。最多尝试 12 次后进入 MySQL 业务死信。人工补发复用原 ID，记录管理员和操作时间。坏消息或消费异常转入 RabbitMQ 诊断死信队列，保留 7 天且最多 10,000 条。待补发进度以 MySQL 为准。 [RabbitMQ 死信路由](https://www.rabbitmq.com/docs/dlx)
- 收件箱只查询当前启用账号的已交付消息，按事件 ID 倒序分页，已读更新限制为当前收件人。若迟到消息的 ID 高于当前翻页游标，刷新可看到它。接口禁用 HTTP 缓存，切换会话立即清除旧页面数据。

依赖通过 Spring Boot BOM 管理。Spring AMQP 使用 Apache-2.0，RabbitMQ 服务端使用 MPL-2.0，Java 客户端可按 Apache-2.0 使用。实现依据官方协议与 API 编写。 [Spring AMQP 许可证](https://github.com/spring-projects/spring-amqp/blob/main/LICENSE.txt) · [RabbitMQ 服务端许可证](https://www.rabbitmq.com/) · [RabbitMQ Java 客户端许可证](https://www.rabbitmq.com/client-libraries/java-client)
