package com.chua.common.support.concurrent.dispatcher.message;

/**
 * 消息处理器接口
 *
 * @since 2025-12-25
 * @author CH
 */
@FunctionalInterface
public interface MessageHandler {

    /**
     * 处理消息。
     * <p>
     * 如果 {@code autoAck=false}，需要手动调用 {@link Acknowledgment#acknowledge()} 确认消息；
     * 处理失败可调用 {@link Acknowledgment#nack(boolean)} 拒绝消息。
     * </p>
     *
     * @param message 消息
     * @param ack     消息确认对象
     */
    void handle(Message message, Acknowledgment ack);

    /**
     * 处理消息（兼容旧版本，自动确认）。
     *
     * @param message 消息
     * @deprecated 使用 {@link #handle(Message, Acknowledgment)} 替代
     */
    @Deprecated
    default void handle(Message message) {
        handle(message, new AutoAcknowledgment());
    }

    /**
     * 自动确认实现：记录本次处理是否确认/失败，并可把结果聚合到外层确认对象。
     * <p>
     * 原来的实现是空操作且 {@code isAcknowledged()} 恒为 true，既无法反映业务是否真的确认，
     * 也无法把失败结果向上传递。本实现维护真实状态；传入 delegate 时，
     * {@code acknowledge()} / {@code nack()} 会同步转发给外层，供多处理器统一聚合。
     * </p>
     *
     * @author CH
     * @since 4.0.0
     */
    class AutoAcknowledgment implements Acknowledgment {

        private final Acknowledgment delegate;

        private boolean acknowledged;

        private boolean failed;

        /**
         * 独立实例（不聚合到外层）。
         */
        public AutoAcknowledgment() {
            this(null);
        }

        /**
         * 带外层聚合实例的自动确认。
         *
         * @param delegate 外层确认对象，可为 null
         */
        public AutoAcknowledgment(Acknowledgment delegate) {
            this.delegate = delegate;
        }

        @Override
        public void acknowledge() {
            acknowledged = true;
            if (delegate != null) {
                delegate.acknowledge();
            }
        }

        @Override
        public void nack(boolean requeue) {
            acknowledged = true;
            failed = true;
            if (delegate != null) {
                delegate.nack(requeue);
            }
        }

        @Override
        public boolean isAcknowledged() {
            return acknowledged;
        }

        /**
         * 本次处理是否失败。
         *
         * @return 失败返回 true
         */
        public boolean isFailed() {
            return failed;
        }
    }
}
