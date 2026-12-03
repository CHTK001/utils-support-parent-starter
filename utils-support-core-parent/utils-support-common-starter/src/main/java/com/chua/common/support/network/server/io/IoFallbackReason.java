package com.chua.common.support.network.server.io;

/**
 * I/O 后端降级原因。
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum IoFallbackReason {

    /**
     * 未发生降级，按请求模式生效。
     */
    NONE,

    /**
     * 平台不支持所选模式（例如 Windows 选择 epoll/io_uring，或 macOS 选择 io_uring）。
     */
    OS_UNSUPPORTED,

    /**
     * 内核版本不足（例如 Linux 内核低于 io_uring 要求）。
     */
    KERNEL_TOO_OLD,

    /**
     * native 库存在但加载失败（UnsatisfiedLinkError / 依赖缺失）。
     */
    NATIVE_LOAD_FAILED,

    /**
     * classpath 缺少对应传输类或 native jar。
     */
    CLASS_NOT_FOUND,

    /**
     * 实现家族与所选传输不匹配（JDK 系实现不能使用 Netty 传输）。
     */
    FAMILY_MISMATCH,

    /**
     * 框架不支持所选传输（例如 Vert.x 未适配 io_uring）。
     */
    FRAMEWORK_UNSUPPORTED
}
