package com.campus.canteen.config;

import com.campus.canteen.service.OrderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.amqp.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

@Configuration
@Slf4j
public class RabbitMQConfig {

    // 原有配置（保留）
    @Bean
    public Exchange orderExchange() {
        return ExchangeBuilder.directExchange("order.exchange").durable(true).build();
    }

    @Bean
    public Queue orderCreateQueue() {
        return QueueBuilder.durable("order.create.queue").build();
    }

    @Bean
    public Binding orderCreateBinding() {
        return BindingBuilder.bind(orderCreateQueue()).to(orderExchange()).with("order.create").noargs();
    }

    @Bean
    public Queue orderPaymentQueue() {
        return QueueBuilder.durable("order.payment.queue").build();
    }

    @Bean
    public Binding orderPaymentBinding() {
        return BindingBuilder.bind(orderPaymentQueue()).to(orderExchange()).with("order.payment").noargs();
    }

    // ========== 新增：订单延时队列配置 ==========

    // 延时交换机名称
    public static final String ORDER_DELAYED_EXCHANGE = "order.delayed.exchange";

    // 延时队列名称
    public static final String ORDER_DELAY_QUEUE = "order.delay.queue";

    // 路由键
    public static final String ORDER_DELAY_ROUTING_KEY = "order.delay";

    // 延时队列的死信交换机 / 死信队列 / 死信路由键
    // 消费者抛 AmqpRejectAndDontRequeueException（或消息 TTL 到期、队列超长）时，消息转投到这里，
    // 而不是被静默丢弃 —— 超时取消订单只有 MQ 一条路径，失败消息必须有落点。
    public static final String ORDER_DELAY_DLX = "order.delay.dlx";
    public static final String ORDER_DELAY_DLQ = "order.delay.dlq";
    public static final String ORDER_DELAY_DLQ_ROUTING_KEY = "order.delay.dlq";

    /**
     * 创建延时交换机（使用 x-delayed-message 类型）
     */
    @Bean
    public CustomExchange orderDelayedExchange() {
        Map<String, Object> args = new HashMap<>();
        args.put("x-delayed-type", "direct");
        return new CustomExchange(ORDER_DELAYED_EXCHANGE, "x-delayed-message", true, false, args);
    }

    /**
     * 创建延时队列。
     * 绑定死信交换机：消费失败被 reject 的消息不再原地丢弃，而是投到 order.delay.dlq。
     */
    @Bean
    public Queue orderDelayQueue() {
        return QueueBuilder.durable(ORDER_DELAY_QUEUE)
                .deadLetterExchange(ORDER_DELAY_DLX)
                .deadLetterRoutingKey(ORDER_DELAY_DLQ_ROUTING_KEY)
                .build();
    }

    /**
     * 延时队列的死信交换机（普通 direct 交换机即可，不需要 x-delayed-message）
     */
    @Bean
    public DirectExchange orderDelayDlx() {
        return ExchangeBuilder.directExchange(ORDER_DELAY_DLX).durable(true).build();
    }

    /**
     * 死信队列。这里只做"落点"，不挂消费者：
     * 消息进来说明超时取消失败，需要人工或运维脚本查看后决定重放还是手工归还库存。
     * 一旦给它挂上自动消费者，就等于又造了一条隐式重试链路，反而掩盖问题。
     */
    @Bean
    public Queue orderDelayDlq() {
        return QueueBuilder.durable(ORDER_DELAY_DLQ).build();
    }

    /**
     * 死信队列绑定到死信交换机
     */
    @Bean
    public Binding orderDelayDlqBinding(Queue orderDelayDlq, DirectExchange orderDelayDlx) {
        return BindingBuilder.bind(orderDelayDlq)
                .to(orderDelayDlx)
                .with(ORDER_DELAY_DLQ_ROUTING_KEY);
    }

    /**
     * 绑定延时队列到延时交换机
     */
    @Bean
    public Binding orderDelayBinding(Queue orderDelayQueue, CustomExchange orderDelayedExchange) {
        return BindingBuilder.bind(orderDelayQueue)
                .to(orderDelayedExchange)
                .with(ORDER_DELAY_ROUTING_KEY)
                .noargs();
    }

    // ========== 发布确认：把"消息是否真的进了 broker"从"猜"变成"知道" ==========

    /**
     * 给 RabbitTemplate 装上发布确认回调。
     *
     * <p>为什么需要：{@code convertAndSend} 正常返回**不等于** broker 收到了。没有确认机制时，
     * 消息在 broker 侧丢失本地完全无感 —— 订单会永久停在"待支付"、库存永久被占。
     * 开启 {@code spring.rabbitmq.publisher-confirm-type=correlated} 后，
     * <b>nack</b>（broker 明确说没收）就本地补偿：取消订单 + 归还库存。
     * 补偿走 {@code OrderService#compensateDelayMessageFailure}，它是幂等的，
     * 所以"假失败"（其实已进 broker）也不会造成重复归还库存。
     *
     * <p>⚠️ <b>不开 returns、也绝不设置 {@code template.setMandatory(true)}</b>（实测踩过，严重）：
     * {@code order.delayed.exchange} 是 {@code x-delayed-message} 交换机，发布时会报
     * {@code {"routed":false}}（延迟期间还没有可投递的队列），于是**每一条正常的延时消息都会被
     * {@code basic.return} 退回**（replyCode=312 NO_ROUTE）。但消息并没有丢 —— 管理 API 实测
     * 3 秒延时的消息 6 秒后正常落到 {@code order.delay.queue}。所以要是一看 returns 就补偿，
     * 就会把所有好订单一律误取消。下面这个 returns 回调保留只为留痕，永不参与补偿。
     *
     * <p>用 {@link ObjectProvider} 延迟取 OrderService：避免
     * RabbitTemplate ← RabbitTemplateCustomizer ← OrderService ← RabbitTemplate 的循环依赖。
     */
    @Bean
    public RabbitTemplateCustomizer rabbitPublishConfirmCustomizer(ObjectProvider<OrderService> orderServiceProvider) {
        return template -> {
            template.setConfirmCallback((correlationData, ack, cause) -> {
                if (ack) {
                    return;
                }
                Long orderId = parseOrderId(correlationData);
                log.error("延时消息未被 broker 确认（nack），cause={}，订单ID={}", cause, orderId);
                compensate(orderServiceProvider, orderId, "延时消息未被 broker 确认，自动取消");
            });

            template.setReturnsCallback(returned -> {
                // 只记录、不补偿：mandatory 关闭后这条回调基本不会触发；
                // 真触发也说明是拓扑/配置问题，不能据此取消订单（见上方 x-delayed-message 的坑）。
                log.error("消息被退回（replyCode={}, replyText={}, exchange={}, routingKey={}），订单ID={}",
                        returned.getReplyCode(), returned.getReplyText(),
                        returned.getExchange(), returned.getRoutingKey(), parseHeaderOrderId(returned));
            });
        };
    }

    /** 只有带 CorrelationData 的发送（延时消息）才是"发送失败的补偿对象"；其它消息只记日志。 */
    private void compensate(ObjectProvider<OrderService> provider, Long orderId, String reason) {
        if (orderId == null) {
            return;
        }
        provider.getObject().compensateDelayMessageFailure(orderId, reason);
    }

    private static Long parseOrderId(CorrelationData correlationData) {
        if (correlationData == null || correlationData.getId() == null) {
            return null;
        }
        try {
            return Long.valueOf(correlationData.getId());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long parseHeaderOrderId(ReturnedMessage returned) {
        Object value = returned.getMessage().getMessageProperties().getHeader("orderId");
        return value instanceof Number ? ((Number) value).longValue() : null;
    }
}
