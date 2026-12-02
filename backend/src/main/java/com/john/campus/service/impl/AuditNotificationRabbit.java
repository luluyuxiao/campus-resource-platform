package com.john.campus.service.impl;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.audit-notifications.mode", havingValue = "rabbitmq")
public class AuditNotificationRabbit {
    static final String EXCHANGE = "campushub.audit";
    static final String QUEUE = "campushub.audit.notifications";
    static final String DEAD_QUEUE = "campushub.audit.notifications.dead";

    private final RabbitTemplate template;
    private final AuditNotificationService notifications;

    public AuditNotificationRabbit(RabbitTemplate template, AuditNotificationService notifications) {
        this.template = template;
        this.notifications = notifications;
    }

    @Bean
    Declarables auditNotificationQueues() {
        DirectExchange exchange = new DirectExchange(EXCHANGE);
        Queue queue = QueueBuilder.durable(QUEUE)
                .maxLength(10_000).withArgument("x-overflow", "reject-publish")
                .deadLetterExchange(EXCHANGE).deadLetterRoutingKey(DEAD_QUEUE).build();
        Queue deadQueue = QueueBuilder.durable(DEAD_QUEUE).maxLength(10_000).ttl(604_800_000).build();
        return new Declarables(exchange, queue, deadQueue,
                BindingBuilder.bind(queue).to(exchange).with(QUEUE),
                BindingBuilder.bind(deadQueue).to(exchange).with(DEAD_QUEUE));
    }

    void publish(long id, String attemptToken) {
        String eventId = Long.toString(id);
        CorrelationData data = new CorrelationData(attemptToken);
        Message message = MessageBuilder.withBody(eventId.getBytes(StandardCharsets.US_ASCII))
                .setContentType(MessageProperties.CONTENT_TYPE_TEXT_PLAIN)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(eventId)
                .build();
        template.send(EXCHANGE, QUEUE, message, data);
        try {
            if (!data.getFuture().get(3, TimeUnit.SECONDS).isAck() || data.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ 未确认路由");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 RabbitMQ 时被中断", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("RabbitMQ 确认超时或失败", ex);
        }
    }

    @RabbitListener(queues = QUEUE)
    void consume(Message message) {
        byte[] body = message.getBody();
        if (body.length == 0 || body.length > 19) {
            throw new AmqpRejectAndDontRequeueException("审核事件 ID 长度有误");
        }
        String idText = new String(body, StandardCharsets.US_ASCII);
        long id;
        try {
            id = Long.parseLong(idText);
        } catch (NumberFormatException ex) {
            throw new AmqpRejectAndDontRequeueException("审核事件 ID 无效");
        }
        if (id <= 0 || !Long.toString(id).equals(idText) || !idText.equals(message.getMessageProperties().getMessageId())
                || !notifications.deliver(id)) {
            throw new AmqpRejectAndDontRequeueException("审核事件 ID 无法核对");
        }
    }
}
