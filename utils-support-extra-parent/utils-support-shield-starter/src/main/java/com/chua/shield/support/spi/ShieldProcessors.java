package com.chua.shield.support.spi;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.file.DefaultFileProcessor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.Manifest;
import java.util.Set;

/**
 * SPI 门户：归档形态处理器与文件处理器的发现与选择。
 *
 * <p>发现统一走 {@link ServiceProvider}（索引 {@code META-INF/extensions/}），
 * 未命中时归档形态回退内置普通 jar 处理，文件处理器回退 {@code default}，保证缺索引时仍可打包。</p>
 */
public final class ShieldProcessors {

    private ShieldProcessors() {
    }

    /**
     * 全部归档形态处理器，按 {@link ShieldArchiveHandler#order()} 降序。
     */
    public static List<ShieldArchiveHandler> archiveHandlers() {
        List<ShieldArchiveHandler> handlers = new ArrayList<>(
                ServiceProvider.of(ShieldArchiveHandler.class).list().values());
        handlers.sort(Comparator.comparingInt(ShieldArchiveHandler::order).reversed());
        return handlers;
    }

    /**
     * 选出能处理该归档的处理器；一个都匹配不上直接报错，不做假成功。
     */
    public static ShieldArchiveHandler archiveHandlerFor(Manifest manifest, Set<String> entryNames) {
        for (ShieldArchiveHandler handler : archiveHandlers()) {
            if (handler.supports(manifest, entryNames)) {
                return handler;
            }
        }
        throw new ShieldException("没有匹配的归档处理器（unsupported archive）");
    }

    /**
     * 全部文件处理器（按 SPI 名）。
     */
    public static Map<String, ShieldFileProcessor> fileProcessors() {
        return new LinkedHashMap<>(ServiceProvider.of(ShieldFileProcessor.class).list());
    }

    /**
     * 按条目名选文件处理器：最长后缀命中优先，未命中回落 {@code default}。
     */
    public static ShieldFileProcessor fileProcessorFor(String entryName) {
        String lower = entryName.toLowerCase(Locale.ROOT);
        Map<String, ShieldFileProcessor> processors = fileProcessors();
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
        for (ShieldFileProcessor processor : processors.values()) {
            if ("default".equalsIgnoreCase(processor.name())) {
                return processor;
            }
        }
        return DefaultFileProcessor.INSTANCE;
    }

    /**
     * 已登记的处理器名（诊断/测试用）。
     */
    public static List<String> fileProcessorNames() {
        return new ArrayList<>(fileProcessors().keySet());
    }
}
