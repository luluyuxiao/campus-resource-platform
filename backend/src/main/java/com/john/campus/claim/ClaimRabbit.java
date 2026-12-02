package com.john.campus.claim;

import com.john.campus.mapper.ClaimMapper;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.limited-claims.enabled", havingValue = "true")
public class ClaimRabbit {
    static final String EXCHANGE = "campushub.limited-claim";
    static final String QUEUE = "campushub.limited-claim.fulfillment";
    static final String DEAD = "campushub.limited-claim.fulfillment.dead";
    private static final Logger log = LoggerFactory.getLogger(ClaimRabbit.class);

    private final RabbitTemplate template;
    private final ClaimPersistence persistence;
    private final ClaimMapper mapper;

    public ClaimRabbit(RabbitTemplate template, ClaimPersistence persistence, ClaimMapper mapper) {
        this.template = template;
        this.persistence = persistence;
        this.mapper = mapper;
    }

    @Bean
    Declarables claimQueues() {
        var exchange = new DirectExchange(EXCHANGE);
        var queue = QueueBuilder.durable(QUEUE).maxLength(10_000).withArgument("x-overflow", "reject-publish")
                .deadLetterExchange(EXCHANGE).deadLetterRoutingKey(DEAD).build();
        var dead = QueueBuilder.durable(DEAD).maxLength(10_000).ttl(604_800_000).build();
        return new Declarables(exchange, queue, dead,
                BindingBuilder.bind(queue).to(exchange).with(QUEUE),
                BindingBuilder.bind(dead).to(exchange).with(DEAD));
    }

    /** Null means the broker acknowledged and routed this attempt. The SQL row remains pending until fulfillment. */
    String publish(String requestId) {
        var correlation = new CorrelationData(UUID.randomUUID().toString());
        var message = MessageBuilder.withBody(requestId.getBytes(StandardCharsets.US_ASCII))
                .setMessageId(requestId)
                .setContentType("text/plain")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        try {
            template.send(EXCHANGE, QUEUE, message, correlation);
            var confirmation = correlation.getFuture().get(3, TimeUnit.SECONDS);
            if (correlation.getReturned() != null) return "UNROUTABLE";
            if (!confirmation.isAck()) return "BROKER_NACK";
            return null;
        } catch (AmqpException ex) {
            return "PUBLISH_FAILED";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "PUBLISH_INTERRUPTED";
        } catch (ExecutionException | TimeoutException ex) {
            return "CONFIRM_UNKNOWN";
        }
    }

    @RabbitListener(queues = QUEUE)
    void consume(Message message) {
        byte[] body = message.getBody();
        if (body.length != 36) throw new AmqpRejectAndDontRequeueException("领取事件 ID 长度有误");
        String id = new String(body, StandardCharsets.US_ASCII);
        try {
            ClaimGate.requireUuid(id);
        } catch (IllegalArgumentException ex) {
            throw new AmqpRejectAndDontRequeueException("领取事件 ID 无效", ex);
        }
        if (!id.equals(message.getMessageProperties().getMessageId())) {
            throw new AmqpRejectAndDontRequeueException("领取消息标识不一致");
        }
        boolean handled;
        try {
            handled = persistence.fulfill(id);
        } catch (RuntimeException ex) {
            try {
                mapper.recordConsumerFailure(id);
            } catch (RuntimeException recordError) {
                log.warn("无法记录领取消费失败, requestId={}, cause={}", id, recordError.getClass().getSimpleName());
            }
            throw new AmqpRejectAndDontRequeueException("领取事务未完成", ex);
        }
        if (!handled) throw new AmqpRejectAndDontRequeueException("领取记录不存在");
        // AUTO ACK runs only after the transactional call has committed and this method returns normally.
    }
}
