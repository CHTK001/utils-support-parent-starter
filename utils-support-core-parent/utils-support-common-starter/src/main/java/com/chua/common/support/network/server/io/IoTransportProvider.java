package com.chua.common.support.network.server.io;

/**
 * 网络 I/O 传输后端提供者（SPI）。
 *
 * <p>实现由可选的 native/框架模块注册到
 * {@code META-INF/extensions/com.chua.common.support.network.server.io.IoTransportProvider}。
 * 契约层不依赖 Netty 或任何 native 库；{@link #available()} 必须自行吞掉
 * {@code NoClassDefFoundError} / {@code UnsatisfiedLinkError} 等链接错误并返回 false。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface IoTransportProvider {

    /**
     * 后端名称，例如 {@code epoll}、{@code io_uring}、{@code kqueue}、{@code netty-nio}。
     *
     * @return 名称
     */
    String name();

    /**
     * 所属传输家族。
     *
     * @return 家族
     */
    TransportFamily family();

    /**
     * 适用平台：{@code linux}、{@code windows}、{@code macos}、{@code bsd}、{@code any}。
     *
     * @return 平台
     */
    String platform();

    /**
     * 同平台内的选择优先级，数值越大越优先。
     *
     * @return 优先级
     */
    int priority();

    /**
     * 当前环境是否可用。
     *
     * <p>只回答"探测层面能否加载"，不保证当前框架真的会用它。
     * 例如 Netty 的 io_uring 在内核较新的 Linux 上探测可用，
     * 但本项目的框架实现未必支持该传输。</p>
     *
     * @return true 表示可用
     */
    boolean available();

    /**
     * 给定传输家族能否真正使用该后端。
     *
     * <p>与 {@link #available()} 的区别：可用是"环境具备"，
     * 可选用是"框架会把它接到真实链路上"。默认实现返回 true，
     * 由确实存在框架能力缺口的实现覆盖，避免解析结果声称一个
     * 实际并未生效的后端。</p>
     *
     * @param family 使用方传输家族
     * @return true 表示该家族能真正使用此后端
     */
    default boolean usableBy(TransportFamily family) {
        return true;
    }

    /**
     * 可读描述，用于启动日志与诊断。
     *
     * @return 描述
     */
    String describe();
}
