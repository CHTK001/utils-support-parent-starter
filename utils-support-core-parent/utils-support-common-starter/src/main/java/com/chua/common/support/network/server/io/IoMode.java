package com.chua.common.support.network.server.io;

/**
 * 网络 I/O 后端模式。
 *
 * <p>只暴露两种用户可选模式：{@link #EPOLL} 表示平台原生就绪型多路复用
 * （Linux epoll / Windows IOCP / macOS、BSD kqueue），{@link #IO_URING}
 * 表示平台原生环形或完成队列（Linux io_uring；Windows IoRing；其余平台无对应
 * 实现时降级到本平台 {@code EPOLL} 基线）。{@link #AUTO} 为默认值，按
 * {@code io_uring → epoll → JDK 默认} 顺序探测。</p>
 *
 * <p>模式名不代表具体的系统调用：例如 Windows 没有 epoll，{@code EPOLL}
 * 在 Windows 上对应 IOCP。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum IoMode {

    /**
     * 自动选择：优先探测 io_uring，其次平台 epoll 基线，最后 JDK 默认。
     *
     * <p>io_uring 当前只探测不选用（Netty 4.2 走 IoHandler 体系，现有框架未接入），
     * 所以 Linux 上实际落在 epoll。</p>
     */
    AUTO("auto"),

    /**
     * 平台原生就绪型多路复用基线（Linux epoll / Windows IOCP / macOS、BSD kqueue）。
     */
    EPOLL("epoll"),

    /**
     * 平台原生环形或完成队列（Linux io_uring；其余平台按规则降级）。
     *
     * <p>当前只做能力探测与降级记录：内核支持也不会生效，
     * 因为 Netty 4.2 的 io_uring 不是 epoll 式 EventLoopGroup 替换，
     * 且现有框架实现（Vert.x）没有 io_uring 传输。</p>
     */
    IO_URING("io_uring");

    /**
     * 配置值
     */
    private final String value;

    IoMode(String value) {
        this.value = value;
    }

    /**
     * 获取配置值。
     *
     * @return 配置值
     */
    public String value() {
        return value;
    }

    /**
     * 解析配置值，大小写不敏感。
     *
     * @param value 配置值，null 或空返回 {@link #AUTO}
     * @return 模式
     * @throws IllegalArgumentException 未知取值
     */
    public static IoMode parse(String value) {
        if (value == null || value.trim().isEmpty()) {
            return AUTO;
        }
        String normalized = value.trim().toLowerCase(java.util.Locale.ROOT);
        for (IoMode mode : values()) {
            if (mode.value.equals(normalized)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("未知的网络 I/O 模式: " + value
                + "，可选值: auto / epoll / io_uring");
    }
}
