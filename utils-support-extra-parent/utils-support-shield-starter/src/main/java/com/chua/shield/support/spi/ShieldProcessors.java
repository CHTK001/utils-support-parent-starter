package com.chua.shield.support.spi;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.file.DefaultFileProcessor;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SPI 门户：根据输入文件内容自动切换归档处理器与文件处理器。
 *
 * <p>正常库模式下经 {@code com.chua.common.support.spi.ServiceProvider} 发现扩展（{@code @Spi} +
 * {@code META-INF/extensions/} 索引）；独立可执行 CLI jar（{@code -cli.jar}，不携带 common-starter）下
 * 自动回落为直接读取同一份 {@code META-INF/extensions/} 索引并实例化实现，保证
 * {@code java -jar utils-support-shield-starter-*.jar fingerprint|pack ...} 开箱即用。</p>
 *
 * <p>归档层：{@link #archiveHandlerFor(ArchiveSource)} 按 {@link ShieldArchiveHandler#order()} 降序
 * 取第一个 {@code supports} 为真的实现（Spring Boot → Quarkus → Micronaut → Vert.x → WAR → OSGi →
 * 解包目录 → 普通 jar）。文件层：{@link #fileProcessorFor(String, byte[])} 既按后缀分派，也会按内容
 * 魔数（{@code CAFEBABE}）把无扩展名的 class 文件自动交给 {@code java} 处理器。</p>
 */
public final class ShieldProcessors {

    private static final String JAVA_PROCESSOR = "java";
    private static final String DEFAULT_PROCESSOR = "default";
    private static final String INDEX_DIR = "META-INF/extensions/";

    private ShieldProcessors() {
    }

    /**
     * 全部归档形态处理器，按 order 降序。
     */
    public static List<ShieldArchiveHandler> archiveHandlers() {
        List<ShieldArchiveHandler> handlers = new ArrayList<>(discover(ShieldArchiveHandler.class).values());
        handlers.sort(Comparator.comparingInt(ShieldArchiveHandler::order).reversed());
        return handlers;
    }

    /**
     * 按输入文件内容自动选择归档处理器；一个都匹配不上直接报错，不做假成功。
     */
    public static ShieldArchiveHandler archiveHandlerFor(ArchiveSource source) {
        for (ShieldArchiveHandler handler : archiveHandlers()) {
            if (handler.supports(source)) {
                return handler;
            }
        }
        throw new ShieldException("没有匹配的归档处理器（unsupported archive）：" + source.fileName());
    }

    /**
     * 按路径自动选择归档处理器（自动识别文件 / 目录）。
     */
    public static ShieldArchiveHandler archiveHandlerFor(Path input) {
        try (ArchiveSource source = ShieldSources.open(input)) {
            return archiveHandlerFor(source);
        }
    }

    /**
     * 检测路径对应的归档处理器名称（诊断 / CLI detect 用）。
     */
    public static String detect(Path input) {
        return archiveHandlerFor(input).name();
    }

    /**
     * 全部文件处理器（键为规范化大写别名，与 ServiceProvider 口径一致）。
     */
    public static Map<String, ShieldFileProcessor> fileProcessors() {
        return new LinkedHashMap<>(discover(ShieldFileProcessor.class));
    }

    /**
     * 按条目名选文件处理器：最长后缀命中优先，未命中回落 {@code default}。
     */
    public static ShieldFileProcessor fileProcessorFor(String entryName) {
        return fileProcessorFor(entryName, null);
    }

    /**
     * 按「内容 + 文件名」选文件处理器：字节码魔数 {@code CAFEBABE} 优先走 {@code java}，
     * 其次按最长后缀命中，最后回落 {@code default}。
     */
    public static ShieldFileProcessor fileProcessorFor(String entryName, byte[] content) {
        Map<String, ShieldFileProcessor> processors = fileProcessors();
        if (isClassMagic(content)) {
            ShieldFileProcessor java = byName(processors, JAVA_PROCESSOR);
            if (java != null) {
                return java;
            }
        }
        String lower = entryName.toLowerCase(Locale.ROOT);
        ShieldFileProcessor best = null;
        int bestLength = -1;
        for (ShieldFileProcessor processor : processors.values()) {
            for (String suffix : processor.suffixes()) {
                String normalized = suffix.toLowerCase(Locale.ROOT);
                if (lower.endsWith(normalized) && normalized.length() > bestLength) {
                    best = processor;
                    bestLength = normalized.length();
                }
            }
        }
        if (best != null) {
            return best;
        }
        ShieldFileProcessor fallback = byName(processors, DEFAULT_PROCESSOR);
        return fallback != null ? fallback : DefaultFileProcessor.INSTANCE;
    }

    private static <T> Map<String, T> discover(Class<T> type) {
        if (serviceProviderAvailable()) {
            return ShieldServiceProviderBridge.list(type);
        }
        return loadFromIndexes(type);
    }

    private static boolean serviceProviderAvailable() {
        try {
            Class.forName("com.chua.common.support.spi.ServiceProvider", false,
                    ShieldProcessors.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 独立 CLI（无 common-starter）时的索引发现：直接读取 {@code META-INF/extensions/<接口 FQN>}，
     * 每条 {@code 别名=实现类FQN} 或 {@code 实现类FQN} 反射实例化。
     */
    static <T> Map<String, T> loadFromIndexes(Class<T> type) {
        Map<String, T> result = new LinkedHashMap<>();
        String resource = INDEX_DIR + type.getName();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = ShieldProcessors.class.getClassLoader();
        }
        try {
            Enumeration<URL> resources = loader.getResources(resource);
            while (resources.hasMoreElements()) {
                URL url = resources.nextElement();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                            continue;
                        }
                        int eq = trimmed.indexOf('=');
                        String alias = eq < 0 ? trimmed : trimmed.substring(0, eq).trim();
                        String className = eq < 0 ? trimmed : trimmed.substring(eq + 1).trim();
                        if (className.isEmpty() || result.containsKey(alias.toUpperCase(Locale.ROOT))) {
                            continue;
                        }
                        T instance = instantiate(className, type);
                        if (instance != null) {
                            result.put(alias.toUpperCase(Locale.ROOT), instance);
                        }
                    }
                }
            }
        } catch (Exception e) {
            throw new ShieldException("读取 SPI 索引失败：" + resource, e);
        }
        return result;
    }

    private static <T> T instantiate(String className, Class<T> type) {
        try {
            Class<?> implementation = Class.forName(className, true, ShieldProcessors.class.getClassLoader());
            if (!type.isAssignableFrom(implementation)) {
                return null;
            }
            return type.cast(implementation.getDeclaredConstructor().newInstance());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ShieldFileProcessor byName(Map<String, ShieldFileProcessor> processors, String name) {
        for (ShieldFileProcessor processor : processors.values()) {
            if (name.equalsIgnoreCase(processor.name())) {
                return processor;
            }
        }
        return null;
    }

    /**
     * class 文件魔数：CAFEBABE。
     */
    public static boolean isClassMagic(byte[] content) {
        return content != null && content.length >= 4
                && (content[0] & 0xFF) == 0xCA && (content[1] & 0xFF) == 0xFE
                && (content[2] & 0xFF) == 0xBA && (content[3] & 0xFF) == 0xBE;
    }

    /**
     * 已登记的处理器名（诊断/测试用）。
     */
    public static List<String> fileProcessorNames() {
        return new ArrayList<>(fileProcessors().keySet());
    }
}
