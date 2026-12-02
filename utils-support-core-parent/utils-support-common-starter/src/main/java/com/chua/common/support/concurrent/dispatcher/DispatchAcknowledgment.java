package com.chua.common.support.concurrent.dispatcher;

/**
 * 分发确认回调：让支持 broker 语义的分发器把 ack / nack 透传给底层客户端。
 * <p>
 * 不关心 ack 的实现（内存、事件总线等）直接使用 {@link #AUTO}：确认是空操作，
 * 与既有「消费即完成」行为一致。Kafka / RabbitMQ 等实现可在订阅回调里传入真实句柄，
 * 由 {@link DispatcherDefinition#dispatchAck(Object, DispatchAcknowledgment)} 触发。
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public interface DispatchAcknowledgment {

    /**
     * 确认消费成功。
     */
    void ack();

    /**
     * 拒绝消息。
     *
     * @param requeue 是否重新入队
     */
    void nack(boolean requeue);

    /**
     * 无操作实现（不支持 broker ack 的传输使用）。
     */
    DispatchAcknowledgment AUTO = new DispatchAcknowledgment() {
        @Override
        public void ack() {
            // 消费即完成
        }

        @Override
        public void nack(boolean requeue) {
            // 无 broker 语义，由上层模板决定是否重新投递
        }
    };
}
