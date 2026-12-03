package com.chua.common.support.network.server.io;

import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 网络 I/O 后端解析器。
 *
 * <p>按“用户模式 + 平台 + 传输家族”选择后端，并在不可用时按规则降级：</p>
 * <ul>
 *   <li>{@code io_uring}：只做能力探测，Linux 上即使内核支持也不会被选中——Netty 4.2 的
 *   io_uring 走 IoHandler 体系而非 epoll 式 EventLoopGroup，且当前框架实现（Vert.x）
 *   没有 io_uring 传输，故降级到本平台 {@code epoll} 基线；仍不可用再降 JDK 默认。</li>
 *   <li>{@code epoll}：Linux epoll；Windows IOCP（由 JDK AIO 提供，Netty 家族则用 netty-nio）；
 *   macOS/BSD kqueue；不可用降 JDK 默认。</li>
 *   <li>JDK 系实现（HttpServer/NIO/AIO）的传输由 JVM 固定，解析结果只用于报告，
 *   显式模式会记录 {@link IoFallbackReason#FAMILY_MISMATCH}。</li>
 * </ul>
 *
 * <p>契约层不依赖 Netty；native/框架传输通过可选 SPI 提供者登记，
 * 找不到时自动降级。解析本身无副作用，可在每次服务器启动时调用。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
public final class IoBackendResolver {

    /**
     * 模式系统属性（部署侧覆盖）
     */
    public static final String MODE_PROPERTY = "plugin.network.io.mode";

    /**
     * 严格模式系统属性：显式模式不可用时启动失败
     */
    public static final String STRICT_PROPERTY = "plugin.network.io.strict";

    /**
     * Netty NIO 兜底名称
     */
    private static final String NETTY_NIO = "netty-nio";

    /**
     * JDK NIO 名称
     */
    private static final String JDK_NIO = "jdk-nio";

    /**
     * JDK AIO 名称
     */
    private static final String JDK_AIO = "jdk-aio";

    /**
     * JDK HttpServer 名称
     */
    private static final String JDK_HTTP = "jdk-http";

    private IoBackendResolver() {
    }

    /**
     * 解析当前服务器应使用的 I/O 后端。
     *
     * @param setting 服务器配置，不允许为 null
     * @param family  传输家族，不允许为 null
     * @return 解析结果
     * @throws IllegalStateException 严格模式下显式模式不可用，或没有任何可用后端
     */
    public static IoBackendSelection resolve(ServerSetting setting, TransportFamily family) {
        IoMode mode = mode(setting);
        boolean strict = strict(setting);
        String platform = platform();
        List<String> chain = chain(mode, platform, family);
        Map<String, IoTransportProvider> providers = providers();

        IoTransportProvider selected = null;
        IoFallbackReason frameworkSkip = IoFallbackReason.NONE;
        for (String candidate : chain) {
            IoTransportProvider provider = providers.get(candidate);
            if (provider == null || !platformMatches(provider.platform(), platform)) {
                continue;
            }
            if (!provider.available()) {
                continue;
            }
            if (!provider.usableBy(family)) {
                // 探测可用，但当前框架不会把它接到真实链路上：
                // 不能选它，否则解析结果会声称一个实际没生效的后端。
                frameworkSkip = IoFallbackReason.FRAMEWORK_UNSUPPORTED;
                log.info("[io] 传输 {} 在本平台探测可用，但 {} 家族无法真正使用它，继续降级",
                        provider.name(), family);
                continue;
            }
            selected = provider;
            break;
        }
        if (selected == null) {
            throw new IllegalStateException("没有可用的网络 I/O 后端: mode=" + mode.value()
                    + " platform=" + platform + " family=" + family + " candidates=" + chain
                    + "，请检查 native jar 或改用 auto");
        }

        IoFallbackReason reason = fallbackReason(mode, platform, family, chain, selected, providers, frameworkSkip);
        boolean jvmFixed = family != TransportFamily.NETTY;
        IoBackendSelection selection = new IoBackendSelection(mode, selected.name(), selected.name(),
                family, platform, reason, jvmFixed, chain);
        if (strict && mode != IoMode.AUTO && reason != IoFallbackReason.NONE) {
            throw new IllegalStateException("显式 I/O 模式不可用且已开启 strict: " + selection.summary());
        }
        if (reason != IoFallbackReason.NONE) {
            log.warn("[io] 后端降级: {}", selection.summary());
        }
        return selection;
    }

    /**
     * 读取模式：部署系统属性优先，其次 ServerSetting。
     *
     * @param setting 配置
     * @return 模式
     */
    private static IoMode mode(ServerSetting setting) {
        String value = System.getProperty(MODE_PROPERTY);
        if (value == null || value.trim().isEmpty()) {
            value = setting.getIoMode();
        }
        return IoMode.parse(value);
    }

    /**
     * 是否严格模式：系统属性或 ServerSetting 任一开启即严格。
     *
     * @param setting 配置
     * @return true 表示严格
     */
    private static boolean strict(ServerSetting setting) {
        return Boolean.parseBoolean(System.getProperty(STRICT_PROPERTY, "false")) || setting.isIoStrict();
    }

    /**
     * 当前平台标识。
     *
     * @return linux/windows/macos/bsd/other
     */
    public static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "macos";
        }
        if (os.contains("linux")) {
            return "linux";
        }
        if (os.contains("bsd")) {
            return "bsd";
        }
        return "other";
    }

    /**
     * 候选链，按优先级排列。
     *
     * @param mode     模式
     * @param platform 平台
     * @param family   家族
     * @return 候选名称列表
     */
    private static List<String> chain(IoMode mode, String platform, TransportFamily family) {
        switch (family) {
            case JDK_HTTP:
                return List.of(JDK_HTTP);
            case JDK_NIO:
                return List.of(JDK_NIO);
            case JDK_AIO:
                return List.of(JDK_AIO);
            case NETTY:
                return nettyChain(mode, platform);
            default:
                return List.of(JDK_NIO);
        }
    }

    /**
     * Netty 家族的候选链。
     *
     * @param mode     模式
     * @param platform 平台
     * @return 候选列表
     */
    private static List<String> nettyChain(IoMode mode, String platform) {
        boolean linux = "linux".equals(platform);
        boolean bsdFamily = "macos".equals(platform) || "bsd".equals(platform);
        switch (mode) {
            case EPOLL:
                if (linux) {
                    return List.of("epoll", NETTY_NIO);
                }
                if (bsdFamily) {
                    return List.of("kqueue", NETTY_NIO);
                }
                return List.of(NETTY_NIO);
            case IO_URING:
                if (linux) {
                    return List.of("io_uring", "epoll", NETTY_NIO);
                }
                if (bsdFamily) {
                    return List.of("kqueue", NETTY_NIO);
                }
                return List.of(NETTY_NIO);
            case AUTO:
            default:
                if (linux) {
                    return List.of("io_uring", "epoll", NETTY_NIO);
                }
                if (bsdFamily) {
                    return List.of("kqueue", NETTY_NIO);
                }
                return List.of(NETTY_NIO);
        }
    }

    /**
     * 计算降级原因。
     *
     * @param mode          模式
     * @param platform      平台
     * @param family        家族
     * @param chain         候选链
     * @param selected      选中的提供者
     * @param providers     全部提供者
     * @param frameworkSkip 因框架能力缺口被跳过的原因，{@link IoFallbackReason#NONE} 表示没有
     * @return 降级原因
     */
    private static IoFallbackReason fallbackReason(IoMode mode, String platform, TransportFamily family,
                                                   List<String> chain, IoTransportProvider selected,
                                                   Map<String, IoTransportProvider> providers,
                                                   IoFallbackReason frameworkSkip) {
        if (family != TransportFamily.NETTY) {
            return mode == IoMode.AUTO ? IoFallbackReason.NONE : IoFallbackReason.FAMILY_MISMATCH;
        }
        if (frameworkSkip != IoFallbackReason.NONE) {
            // 比"首个候选不可用"更准确：环境具备，但框架接不上
            return frameworkSkip;
        }
        if (mode != IoMode.AUTO) {
            if ("windows".equals(platform)) {
                return IoFallbackReason.OS_UNSUPPORTED;
            }
            if (("macos".equals(platform) || "bsd".equals(platform)) && mode == IoMode.IO_URING) {
                return IoFallbackReason.OS_UNSUPPORTED;
            }
        }
        String first = chain.get(0);
        if (selected.name().equals(first)) {
            return IoFallbackReason.NONE;
        }
        if ("windows".equals(platform)) {
            return IoFallbackReason.OS_UNSUPPORTED;
        }
        if ("macos".equals(platform) || "bsd".equals(platform)) {
            return mode == IoMode.IO_URING ? IoFallbackReason.OS_UNSUPPORTED : IoFallbackReason.CLASS_NOT_FOUND;
        }
        IoTransportProvider firstProvider = providers.get(first);
        if (firstProvider == null) {
            return IoFallbackReason.CLASS_NOT_FOUND;
        }
        return IoFallbackReason.NATIVE_LOAD_FAILED;
    }

    /**
     * 平台匹配：提供者平台为 {@code any} 或与当前平台一致。
     *
     * @param providerPlatform 提供者平台
     * @param current          当前平台
     * @return true 表示匹配
     */
    private static boolean platformMatches(String providerPlatform, String current) {
        return providerPlatform == null || "any".equalsIgnoreCase(providerPlatform)
                || providerPlatform.equalsIgnoreCase(current);
    }

    /**
     * 收集内置与 SPI 提供者。SPI 同名时覆盖内置实现。
     *
     * @return 名称到提供者的映射
     */
    private static Map<String, IoTransportProvider> providers() {
        Map<String, IoTransportProvider> map = new LinkedHashMap<>();
        register(map, new JdkNioProvider());
        register(map, new JdkAioProvider());
        register(map, new JdkHttpProvider());
        register(map, new EpollProvider());
        register(map, new KQueueProvider());
        register(map, new IoUringProvider());
        register(map, new NettyNioProvider());
        try {
            for (IoTransportProvider provider : ServiceProvider.of(IoTransportProvider.class).collect()) {
                register(map, provider);
            }
        } catch (Throwable t) {
            log.debug("[io] 跳过 I/O 传输 SPI 发现: {}", t.toString());
        }
        return map;
    }

    /**
     * 注册提供者（同名覆盖）。
     *
     * @param map      映射
     * @param provider 提供者
     */
    private static void register(Map<String, IoTransportProvider> map, IoTransportProvider provider) {
        if (provider != null && provider.name() != null) {
            map.put(provider.name(), provider);
        }
    }

    /**
     * JDK NIO 提供者（永远可用）。
     */
    private static final class JdkNioProvider implements IoTransportProvider {
        @Override
        public String name() {
            return JDK_NIO;
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.JDK_NIO;
        }

        @Override
        public String platform() {
            return "any";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String describe() {
            return "JDK NIO Selector";
        }
    }

    /**
     * JDK AIO 提供者（永远可用）。
     */
    private static final class JdkAioProvider implements IoTransportProvider {
        @Override
        public String name() {
            return JDK_AIO;
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.JDK_AIO;
        }

        @Override
        public String platform() {
            return "any";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String describe() {
            return "JDK AsynchronousChannelGroup";
        }
    }

    /**
     * JDK HttpServer 提供者（永远可用）。
     */
    private static final class JdkHttpProvider implements IoTransportProvider {
        @Override
        public String name() {
            return JDK_HTTP;
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.JDK_HTTP;
        }

        @Override
        public String platform() {
            return "any";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String describe() {
            return "com.sun.net.httpserver";
        }
    }

    /**
     * Netty NIO 兜底提供者：只做类存在性判断，不依赖 Netty。
     */
    private static final class NettyNioProvider implements IoTransportProvider {
        @Override
        public String name() {
            return NETTY_NIO;
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.NETTY;
        }

        @Override
        public String platform() {
            return "any";
        }

        @Override
        public int priority() {
            return 0;
        }

        @Override
        public boolean available() {
            try {
                Class.forName("io.netty.channel.nio.NioEventLoopGroup", false,
                        Thread.currentThread().getContextClassLoader());
                return true;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public String describe() {
            return "Netty NIO transport";
        }
    }

    /**
     * Netty epoll 提供者（Linux，反射探测，无编译期依赖）。
     */
    private static final class EpollProvider implements IoTransportProvider {
        @Override
        public String name() {
            return "epoll";
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.NETTY;
        }

        @Override
        public String platform() {
            return "linux";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public boolean available() {
            return nettyAvailable("io.netty.channel.epoll.Epoll");
        }

        @Override
        public String describe() {
            return "Netty epoll (linux)";
        }
    }

    /**
     * Netty kqueue 提供者（macOS/BSD，反射探测，无编译期依赖）。
     */
    private static final class KQueueProvider implements IoTransportProvider {
        @Override
        public String name() {
            return "kqueue";
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.NETTY;
        }

        @Override
        public String platform() {
            return "any";
        }

        @Override
        public int priority() {
            return 100;
        }

        @Override
        public boolean available() {
            return nettyAvailable("io.netty.channel.kqueue.KQueue");
        }

        @Override
        public String describe() {
            return "Netty kqueue (macos/bsd)";
        }
    }

    /**
     * Netty io_uring 提供者（Linux，反射探测，无编译期依赖）。
     */
    private static final class IoUringProvider implements IoTransportProvider {
        @Override
        public String name() {
            return "io_uring";
        }

        @Override
        public TransportFamily family() {
            return TransportFamily.NETTY;
        }

        @Override
        public String platform() {
            return "linux";
        }

        @Override
        public int priority() {
            return 110;
        }

        @Override
        public boolean available() {
            return nettyAvailable("io.netty.channel.uring.IoUring");
        }

        /**
         * io_uring 当前无法被任何在用框架真正使用，只能探测。
         *
         * <p>Netty 4.2 的 io_uring 不是 epoll 那种「换 {@code EventLoopGroup} +
         * {@code ServerChannel}」的用法：该制品里根本没有 {@code IoUringEventLoopGroup}，
         * 它走新的 {@code IoHandler} 体系（{@code IoUringIoHandler} +
         * {@code MultiThreadIoEventLoopGroup}）。本仓库唯一的 Netty 家族实现
         * （Vert.x）只支持 nio/epoll/kqueue，没有 io_uring 传输。</p>
         *
         * <p>所以内核能力可以探测并记录，但不能把它当成已生效的后端。</p>
         *
         * @param family 使用方传输家族
         * @return 恒 false：探测可用不等于框架接得上
         */
        @Override
        public boolean usableBy(TransportFamily family) {
            return false;
        }

        @Override
        public String describe() {
            return "Netty io_uring (linux, detect-only: Netty 4.2 uses IoHandler, no framework consumes it)";
        }
    }

    /**
     * 反射探测 Netty 传输是否可用；类缺失或链接错误返回 false。
     *
     * @param className Netty 传输入口类名
     * @return true 表示可用
     */
    private static boolean nettyAvailable(String className) {
        try {
            Class<?> type = Class.forName(className, true, Thread.currentThread().getContextClassLoader());
            return Boolean.TRUE.equals(type.getMethod("isAvailable").invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }
}
