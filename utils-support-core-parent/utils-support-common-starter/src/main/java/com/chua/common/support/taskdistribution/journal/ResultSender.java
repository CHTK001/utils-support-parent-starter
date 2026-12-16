package com.chua.common.support.taskdistribution.journal;

/**
 * 写回发送器：把一条待写回结果投递到派发节点。
 *
 * <p>传输实现由宿主提供（HTTP、消息队列均可）；返回 {@code true} 表示对方已接收，
 * 返回 {@code false} 或抛异常表示需要重试。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@FunctionalInterface
public interface ResultSender {

    /**
     * 发送一条待写回结果。
     *
     * @param envelope 记录
     * @return true 表示派发节点已接收
     * @throws Exception 传输异常（按失败重试处理）
     */
    boolean send(ResultEnvelope envelope) throws Exception;
}
