package com.chua.common.support.concurrent.dispatcher;

import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.utils.BeanUtils;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 分发器注册定义工具类，封装单个订阅方法及其目标主题。
 * <p>
 * 每个被 {@code @Subscribe} 注解标记的方法都会对应一个 {@code DispatcherDefinition}，
 * 在消息到达时由该对象负责将消息体转换为目标方法参数类型并执行反射调用。
 * </p>
 * <p>
 * 方法可声明第二个参数 {@link DispatchAcknowledgment}：支持 broker ack 的分发器通过
 * {@link #dispatchAck(Object, DispatchAcknowledgment)} 把确认句柄透传给业务方法；
 * 只声明一个参数的旧方法保持「消费即完成」语义。
 * </p>
 *
 * @author CH
 * @since 2025-11-26
 */
@Slf4j
public class DispatcherDefinition {

    /**
     * 订阅者对象实例
     *
     * Subscriber
     */
    @Getter
    private final Object subscriber;

    /**
     * 目标方法
     */
    private final Method method;

    /**
     * 订阅的主题列表。
     *
     * Topics
     */
    @Getter
    private final List<String> topics;

    /**
     * 目标方法是否声明了 {@link DispatchAcknowledgment} 参数。
     */
    private final boolean ackAware;

    /**
     * 创建订阅定义实例。
     *
     * @param subscriber 订阅者对象实例
     * @param method 目标订阅方法
     * @param topics 订阅主题列表
     */
    public DispatcherDefinition(Object subscriber, Method method, List<String> topics) {
        this.subscriber = subscriber;
        this.method = method;
        this.topics = topics;
        Class<?>[] parameterTypes = method.getParameterTypes();
        this.ackAware = parameterTypes.length >= 2
                && DispatchAcknowledgment.class.isAssignableFrom(parameterTypes[1]);
    }

    /**
     * 分派消息到目标方法（无 broker 确认语义）。
     *
     * @param body 消息体
     */
    public void dispatch(Object body) {
        dispatchAck(body, DispatchAcknowledgment.AUTO);
    }

    /**
     * 分派消息到目标方法，并在方法成功/失败后触发确认回调。
     *
     * @param body           消息体
     * @param acknowledgment 确认句柄，null 视为 {@link DispatchAcknowledgment#AUTO}
     */
    public void dispatchAck(Object body, DispatchAcknowledgment acknowledgment) {
        DispatchAcknowledgment ack = acknowledgment == null ? DispatchAcknowledgment.AUTO : acknowledgment;
        try {
            var paramType = method.getParameterTypes()[0];
            var converted = BeanUtils.convert(body, paramType);
            if (converted == null) {
                log.warn("消息体无法转换为目标类型，方法：{}，目标类型：{}", method.getName(), paramType);
                ack.ack();
                return;
            }
            // 订阅者可能为 package-private/内部类，需放开访问权限（与 KcpClient.safeInvoke 一致）
            // ReflectUtils.invoke 基于 MethodHandles，无法访问非公开方法，需原生 setAccessible
            ReflectUtils.setAccessibleAccessible(method);
            if (ackAware) {
                ReflectUtils.invoke(subscriber, method.getName(), method.getReturnType(),
                        method.getParameterTypes(), converted, ack);
            } else {
                ReflectUtils.invoke(subscriber, method.getName(), method.getReturnType(),
                        method.getParameterTypes(), converted);
                ack.ack();
            }
        } catch (Exception e) {
            log.error("反射调用订阅方法失败，方法：{}", method.getName(), e);
            ack.nack(true);
        }
    }

    /**
     * 目标方法是否声明了确认参数。
     *
     * @return true 表示方法形参含 {@link DispatchAcknowledgment}
     */
    public boolean isAckAware() {
        return ackAware;
    }
}
