package com.chua.osgi.support.publish;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.osgi.BundleLifecycleListener;
import com.chua.common.support.osgi.OsgiBundle;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.osgi.support.FelixOsgiLauncher;
import lombok.extern.slf4j.Slf4j;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.wiring.BundleWiring;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * bundle SPI 自动发布器（纯 Java，无 Spring 依赖）。
 *
 * <p>监听 bundle 生命周期：bundle 启动（STARTED）时扫描其中的 SPI 实现
 * 并发布为 OSGi 服务，同步登记进宿主 {@code ServiceProvider}；
 * bundle 停止 / 卸载 / 更新时按符号名自动反注册，保证外部 jar 的服务随插件存亡。</p>
 *
 * <p>SPI 实现的发现是两者并集（{@code @Spi} 注解优先，不需要任何索引）：</p>
 * <ol>
 *   <li>扫描 bundle 内全部 {@code .class}（带数量上限，防止大 jar 拖慢框架
 *       事件线程），保留标注 {@link Spi} 的可实例化类——纯注解写法零配置即生效；</li>
 *   <li>同时读取标准 SPI 索引 {@code META-INF/extensions/<接口全限定名>} 补收
 *       未被扫描到（如类上限截断）的实现，索引只是兜底。</li>
 * </ol>
 *
 * <p>每个实现按其全部业务接口（跨类层级收集、排除框架接口）逐个发布；
 * 实例由 bundle 自身的 classloader 创建。无符号名的 bundle（纯 SSH 安装的裸 jar）
 * 无法按符号名反注册，跳过不发布。</p>
 *
 * <p>本类与 Spring 侧薄委托 {@code BundleSpiAutoPublisher} 共用同一实现，
 * 保证纯 Java 宿主与 Spring 宿主发现/桥接口径完全一致。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
public class BundleSpiAutoPublisher implements BundleLifecycleListener {

    /**
     * 标准 SPI 索引目录。
     */
    private static final String SPI_INDEX_DIR = "META-INF/extensions";

    /**
     * 默认扫描上限（单 bundle 最多检查的 class 文件数）。
     */
    public static final int DEFAULT_MAX_SCAN_CLASSES = 2000;

    /**
     * Felix osgi 启动器。
     */
    private final FelixOsgiLauncher launcher;

    /**
     * 框架内服务发布门面。
     */
    private final FelixServicePublisher publisher;

    /**
     * 是否启用自动发布；关闭时监听器仍在但不做扫描（便于宿主动态开关）。
     */
    private volatile boolean enabled = true;

    /**
     * 单 bundle 扫描上限。
     */
    private volatile int maxScanClasses = DEFAULT_MAX_SCAN_CLASSES;

    /**
     * 已按 bundle 符号名发布的实例（用于停止 / 卸载时反注册）。
     */
    private final ConcurrentMap<String, List<Object>> publishedByBundle = new ConcurrentHashMap<>();

    /** 宿主销毁后拒绝异步到达的 bundle 事件。 */
    private volatile boolean closed;

    /**
     * 宿主 ServiceProvider 入口桥：把 bundle 发布的 SPI 实现同步登记给宿主侧
     * 消费入口（NativeServices / ServiceProvider.of(type).getExtension），并在
     * bundle 停止 / 卸载 / 更新时同步摘除，避免宿主残留幽灵实现。
     */
    private final HostSpiRegistryBridge hostBridge = new HostSpiRegistryBridge();

    /**
     * 构造自动发布器（默认启用，上限 {@link #DEFAULT_MAX_SCAN_CLASSES}）。
     *
     * @param launcher  Felix osgi 启动器
     * @param publisher 框架内服务发布门面
     */
    public BundleSpiAutoPublisher(FelixOsgiLauncher launcher, FelixServicePublisher publisher) {
        this.launcher = launcher;
        this.publisher = publisher;
    }

    /**
     * 设置是否启用自动发布。
     *
     * @param enabled 启用返回 {@code true}
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * 设置单 bundle 扫描上限（至少 1）。
     *
     * @param maxScanClasses 上限
     */
    public void setMaxScanClasses(int maxScanClasses) {
        this.maxScanClasses = Math.max(1, maxScanClasses);
    }

    /**
     * 注册框架级监听器，并补发布启动时已处于 ACTIVE 状态 bundle 中的 SPI 实现。
     */
    public void init() {
        launcher.addListener(this);
        if (!enabled || publisher == null || !publisher.isActive()) {
            return;
        }
        BundleContext context = launcher.getFrameworkBundleContext();
        if (context == null) {
            return;
        }
        for (Bundle bundle : context.getBundles()) {
            if (bundle.getState() != Bundle.ACTIVE) {
                continue;
            }
            String symbolicName = bundle.getSymbolicName();
            if (symbolicName != null && !symbolicName.isBlank()) {
                publishBundle(symbolicName);
            }
        }
    }

    /**
     * 注销框架级监听器并摘除全部桥接登记。
     */
    public synchronized void destroy() {
        closed = true;
        if (launcher != null) {
            launcher.removeListener(this);
        }
        for (String symbolicName : List.copyOf(publishedByBundle.keySet())) {
            unpublishBundle(symbolicName);
        }
        hostBridge.unregisterAll();
    }

    @Override
    public void onBundleInstalled(String symbolicName) {
        // 安装不发布：bundle 可能尚未启动，等 STARTED 再发布
    }

    @Override
    public void onBundleStarted(String symbolicName) {
        publishBundle(symbolicName);
    }

    @Override
    public void onBundleStopped(String symbolicName) {
        unpublishBundle(symbolicName);
    }

    @Override
    public void onBundleUpdated(String symbolicName, String newVersion) {
        // 更新后 bundle 若处于活动态会重新启动并再次触发 STARTED 补发布；
        // 这里先反注册旧版本实例，避免新旧并存
        unpublishBundle(symbolicName);
    }

    @Override
    public void onBundleUninstalled(String symbolicName) {
        unpublishBundle(symbolicName);
    }

    @Override
    public void onBundleStateChanged(String symbolicName, String oldState, String newState) {
        // 状态变化由 STARTED / STOPPED 细化回调处理
    }

    /**
     * 发布 bundle 中的 SPI 实现。
     *
     * @param symbolicName bundle 符号名
     */
    private synchronized void publishBundle(String symbolicName) {
        if (closed || !enabled || publisher == null || !publisher.isActive()) {
            return;
        }
        if (symbolicName == null || symbolicName.isBlank() || symbolicName.startsWith("#")) {
            // 无符号名的裸 bundle 无法按符号名反注册，跳过
            return;
        }
        // 幂等：重复 STARTED 先清理旧注册
        List<Object> previous = publishedByBundle.remove(symbolicName);
        hostBridge.unregister(symbolicName);
        unpublishAll(previous);
        Bundle bundle = nativeBundle(symbolicName);
        if (bundle == null) {
            return;
        }
        ClassLoader classLoader = classLoaderOf(bundle);
        if (classLoader == null) {
            log.warn("[osgi] bundle {} 无法获取 classloader，跳过 SPI 自动发布", symbolicName);
            return;
        }
        Set<Class<?>> implClasses = new LinkedHashSet<>();
        // 注解扫描为主路径（零索引即可）；索引并集兜底扫描上限截断的类
        scanSpiClasses(symbolicName, bundle, classLoader, implClasses);
        readSpiIndex(symbolicName, bundle, classLoader, implClasses);
        if (implClasses.isEmpty()) {
            return;
        }
        List<Object> instances = new ArrayList<>();
        for (Class<?> impl : implClasses) {
            Object instance = instantiate(symbolicName, impl);
            if (instance == null) {
                continue;
            }
            boolean registered = false;
            for (Class<?> type : publishableInterfaces(impl)) {
                if (publishSafely(symbolicName, type, instance)) {
                    registered = true;
                    hostBridge.register(symbolicName, type, instance);
                }
            }
            if (registered) {
                instances.add(instance);
            } else {
                closeOwnedInstance(instance);
            }
        }
        if (!instances.isEmpty()) {
            publishedByBundle.put(symbolicName, instances);
            log.info("[osgi] bundle {} 自动发布 {} 个 SPI 服务", symbolicName, instances.size());
        }
    }

    /**
     * 反注册 bundle 发布的全部 SPI 服务。
     *
     * @param symbolicName bundle 符号名
     */
    private synchronized void unpublishBundle(String symbolicName) {
        if (symbolicName == null || symbolicName.isBlank()) {
            return;
        }
        List<Object> instances = publishedByBundle.remove(symbolicName);
        hostBridge.unregister(symbolicName);
        unpublishAll(instances);
    }

    /**
     * 反注册实例列表（幂等）。
     *
     * @param instances 已发布实例
     */
    private void unpublishAll(List<Object> instances) {
        if (instances == null || instances.isEmpty()) {
            return;
        }
        int removed = 0;
        for (Object instance : instances) {
            try {
                if (publisher != null && publisher.unpublish(instance)) {
                    removed++;
                }
            } catch (Exception | LinkageError ex) {
                log.warn("[osgi] SPI 服务反注册失败: {}", ex.getMessage());
            }
            closeOwnedInstance(instance);
        }
        if (removed > 0) {
            log.info("[osgi] 已反注册 {} 个 SPI 服务", removed);
        }
    }

    /** 只释放本发布器亲自构造的实例，不接管 Spring 或外部注册对象。 */
    private void closeOwnedInstance(Object instance) {
        if (instance instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception | LinkageError ex) {
                log.warn("[osgi] SPI 资源释放失败: {}", ex.getMessage());
            }
        }
    }

    /**
     * 读取 bundle 内标准 SPI 索引（兜底）。
     *
     * @param symbolicName bundle 符号名
     * @param bundle       原生 bundle
     * @param classLoader  bundle classloader
     * @param implClasses  收集到的实现类
     */
    private void readSpiIndex(String symbolicName, Bundle bundle, ClassLoader classLoader,
                              Set<Class<?>> implClasses) {
        Enumeration<URL> entries;
        try {
            entries = bundle.findEntries(SPI_INDEX_DIR, null, false);
        } catch (Exception ex) {
            log.warn("[osgi] bundle {} 读取 SPI 索引失败: {}", symbolicName, ex.getMessage());
            return;
        }
        if (entries == null || !entries.hasMoreElements()) {
            return;
        }
        while (entries.hasMoreElements()) {
            URL url = entries.nextElement();
            String fileName = url.getPath();
            fileName = fileName.substring(fileName.lastIndexOf('/') + 1);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String implName = line.trim();
                    if (implName.isEmpty() || implName.startsWith("#")) {
                        continue;
                    }
                    int separator = implName.indexOf('=');
                    if (separator > 0) {
                        implName = implName.substring(separator + 1).trim();
                    }
                    if (implName.isEmpty()) {
                        continue;
                    }
                    loadSpiClass(symbolicName, implName, classLoader, implClasses);
                }
            } catch (Exception ex) {
                log.warn("[osgi] bundle {} SPI 索引 {} 读取失败: {}", symbolicName, fileName, ex.getMessage());
            }
        }
    }

    /**
     * 扫描 bundle 内标注 {@link Spi} 的可实例化类（带数量上限）。
     */
    private void scanSpiClasses(String symbolicName, Bundle bundle, ClassLoader classLoader,
                                Set<Class<?>> implClasses) {
        int max = Math.max(1, maxScanClasses);
        int visited = 0;
        Enumeration<URL> entries;
        try {
            entries = bundle.findEntries("/", "*.class", true);
        } catch (Exception ex) {
            log.warn("[osgi] bundle {} 扫描 class 失败: {}", symbolicName, ex.getMessage());
            return;
        }
        if (entries == null) {
            return;
        }
        while (entries.hasMoreElements() && visited < max) {
            URL url = entries.nextElement();
            visited++;
            String className = classNameOf(url);
            if (className == null || className.indexOf('$') >= 0) {
                continue;
            }
            loadSpiClass(symbolicName, className, classLoader, implClasses);
        }
        if (visited >= max) {
            log.warn("[osgi] bundle {} class 扫描达到上限 {}，可能遗漏 @Spi 实现", symbolicName, max);
        }
    }

    /**
     * 加载并收集标注 {@link Spi} 的实现类（不初始化）。
     */
    private void loadSpiClass(String symbolicName, String className, ClassLoader classLoader,
                              Set<Class<?>> implClasses) {
        try {
            Class<?> clazz = ReflectUtils.forNameWithoutInit(className, classLoader);
            if (clazz != null && clazz.isAnnotationPresent(Spi.class) && !clazz.isInterface()
                    && !Modifier.isAbstract(clazz.getModifiers())) {
                implClasses.add(clazz);
            }
        } catch (Throwable ex) {
            log.debug("[osgi] bundle {} SPI 类 {} 加载失败: {}", symbolicName, className, ex.getMessage());
        }
    }

    /**
     * 由 bundle 资源 URL 解析 class 全限定名。
     */
    private String classNameOf(URL url) {
        String path = url.getPath();
        if (path == null || !path.endsWith(".class")) {
            return null;
        }
        path = path.substring(0, path.length() - ".class".length());
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        return path.replace('/', '.');
    }

    /**
     * 实例化 SPI 实现（无参构造）。
     */
    private Object instantiate(String symbolicName, Class<?> clazz) {
        try {
            return ReflectUtils.newInstance(clazz.getDeclaredConstructor());
        } catch (Throwable ex) {
            log.warn("[osgi] bundle {} SPI 实现 {} 实例化失败: {}", symbolicName, clazz.getName(), ex.getMessage());
            return null;
        }
    }

    /**
     * 按捕获类型安全发布。
     */
    private <T> boolean publishSafely(String symbolicName, Class<T> type, Object instance) {
        try {
            return publisher.publish(type, type.cast(instance));
        } catch (Exception | LinkageError ex) {
            log.warn("[osgi] bundle {} SPI 服务发布失败: {} - {}", symbolicName, type.getName(), ex.getMessage());
            return false;
        }
    }

    /**
     * 按符号名取框架内原生 bundle（活动态优先、版本最高、bundleId 最大）。
     */
    private Bundle nativeBundle(String symbolicName) {
        BundleContext context = launcher.getFrameworkBundleContext();
        if (context == null) {
            return null;
        }
        OsgiBundle best = null;
        for (OsgiBundle candidate : launcher.getBundles()) {
            if (candidate == null || !symbolicName.equals(candidate.getSymbolicName())) {
                continue;
            }
            if (best == null) {
                best = candidate;
                continue;
            }
            if (candidate.isActive() != best.isActive()) {
                if (candidate.isActive()) {
                    best = candidate;
                }
                continue;
            }
            int byVersion = versionOf(candidate).compareTo(versionOf(best));
            if (byVersion > 0 || (byVersion == 0 && candidate.getBundleId() > best.getBundleId())) {
                best = candidate;
            }
        }
        if (best == null) {
            return null;
        }
        return context.getBundle(best.getBundleId());
    }

    /**
     * 解析 bundle 版本号（不可解析时按 0.0.0 处理）。
     */
    private static org.osgi.framework.Version versionOf(OsgiBundle bundle) {
        try {
            return org.osgi.framework.Version.parseVersion(bundle.getVersion());
        } catch (Exception ex) {
            return org.osgi.framework.Version.emptyVersion;
        }
    }

    /**
     * 取 bundle 自身的 classloader。
     */
    private ClassLoader classLoaderOf(Bundle bundle) {
        try {
            BundleWiring wiring = bundle.adapt(BundleWiring.class);
            return wiring == null ? null : wiring.getClassLoader();
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 收集类可发布给 OSGi 的业务接口（跨类层级、去重、排除框架接口）。
     *
     * @param clazz 实现类类型
     * @return 可发布接口列表
     */
    static List<Class<?>> publishableInterfaces(Class<?> clazz) {
        Set<Class<?>> result = new LinkedHashSet<>();
        for (Class<?> current = clazz; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Class<?> iface : current.getInterfaces()) {
                collectInterfaces(iface, result);
            }
        }
        result.removeIf(BundleSpiAutoPublisher::isExcludedInterface);
        return Wraps.list(new ArrayList<>(result));
    }

    private static void collectInterfaces(Class<?> iface, Set<Class<?>> result) {
        if (isExcludedInterface(iface)) {
            return;
        }
        result.add(iface);
        for (Class<?> parent : iface.getInterfaces()) {
            collectInterfaces(parent, result);
        }
    }

    private static boolean isExcludedInterface(Class<?> type) {
        String name = type.getName();
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jakarta.")
                || name.startsWith("org.springframework.") || name.startsWith("org.osgi.")
                || name.startsWith("lombok.");
    }
}
