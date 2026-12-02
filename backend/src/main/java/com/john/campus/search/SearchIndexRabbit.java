package com.john.campus.search;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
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
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.full-text.enabled", havingValue = "true")
class SearchIndexRabbit {
    static final String EXCHANGE = "campushub.search";
    static final String QUEUE = "campushub.search.index";
    static final String DEAD = "campushub.search.index.dead";
    private static final String ATTEMPT_HEADER = "index-attempt";

    private final RabbitTemplate rabbit;
    private final SearchIndexJobs jobs;

    SearchIndexRabbit(RabbitTemplate rabbit, SearchIndexJobs jobs) {
        this.rabbit = rabbit;
        this.jobs = jobs;
    }

    @Bean
    Declarables searchIndexQueues() {
        DirectExchange exchange = new DirectExchange(EXCHANGE);
        Queue queue = QueueBuilder.durable(QUEUE).maxLength(10_000).withArgument("x-overflow", "reject-publish")
                .deadLetterExchange(EXCHANGE).deadLetterRoutingKey(DEAD).build();
        Queue dead = QueueBuilder.durable(DEAD).maxLength(10_000).ttl(604_800_000).build();
        return new Declarables(exchange, queue, dead, BindingBuilder.bind(queue).to(exchange).with(QUEUE),
                BindingBuilder.bind(dead).to(exchange).with(DEAD));
    }

    void publish(long id, long revision, String token) {
        String key = id + ":" + revision;
        CorrelationData correlation = new CorrelationData(UUID.randomUUID().toString());
        Message message = MessageBuilder.withBody(key.getBytes(StandardCharsets.US_ASCII))
                .setMessageId(key).setHeader(ATTEMPT_HEADER, token)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
        rabbit.send(EXCHANGE, QUEUE, message, correlation);
        try {
            if (!correlation.getFuture().get(3, TimeUnit.SECONDS).isAck() || correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ 未确认索引路由");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("索引发布被中断", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("索引发布确认失败", ex);
        }
    }

    @RabbitListener(queues = QUEUE)
    void consume(Message message) {
        if (message.getBody().length > 39) throw invalidMessage();
        String key = new String(message.getBody(), StandardCharsets.US_ASCII);
        String[] parts = key.split(":", -1);
        if (parts.length != 2 || !key.equals(message.getMessageProperties().getMessageId())) throw invalidMessage();
        long id;
        long revision;
        try {
            id = Long.parseLong(parts[0]);
            revision = Long.parseLong(parts[1]);
        } catch (NumberFormatException ex) {
            throw invalidMessage();
        }
        if (id <= 0 || revision < 0 || !key.equals(id + ":" + revision)) throw invalidMessage();
        Object header = message.getMessageProperties().getHeaders().get(ATTEMPT_HEADER);
        // 升级前遗留消息没有认领令牌。MySQL 到期后会按新协议重投该任务。
        if (header == null) return;
        if (!(header instanceof String token) || !isCanonicalUuid(token)) throw invalidMessage();
        jobs.consume(id, revision, token);
    }

    private boolean isCanonicalUuid(String token) {
        if (token.length() != 36) return false;
        try {
            return token.equals(UUID.fromString(token).toString());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private AmqpRejectAndDontRequeueException invalidMessage() {
        return new AmqpRejectAndDontRequeueException("索引事件格式无效");
    }
}
