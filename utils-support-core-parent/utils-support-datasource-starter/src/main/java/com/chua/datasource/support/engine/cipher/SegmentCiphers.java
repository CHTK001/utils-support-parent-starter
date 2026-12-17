package com.chua.datasource.support.engine.cipher;

import com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher;
import com.chua.common.support.spi.ServiceProvider;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 段加解密算法解析器：按名从 SPI 目录取实现，缺省回落默认算法。
 *
 * <p>口径：</p>
 * <ul>
 *   <li>名字为空 → 取 {@code @SpiDefault} 实现（当前是 {@code aes-gcm}）；</li>
 *   <li>名字非空 → 必须命中，未命中直接抛错（静默回落会在读旧数据时用错算法，
 *       表现为「解不开」而不是「找不到算法」）；</li>
 *   <li>同一名字的实例缓存复用（实现按契约无状态）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.51
 */
public final class SegmentCiphers {

    /**
     * 默认算法名（与 {@link AesGcmSegmentCipher} 的 {@code @Spi} 值一致）
     */
    public static final String DEFAULT_NAME = "aes-gcm";

    /**
     * 已解析实例缓存：名字 → 实现
     */
    private static final Map<String, SegmentCipher> CACHE = new ConcurrentHashMap<>();

    /**
     * 工具类，禁止实例化
     */
    private SegmentCiphers() {
    }

    /**
     * 按名取段加解密实现。
     *
     * @param name 算法名，可为空（空表示默认算法）
     * @return 实现，非 null
     */
    public static SegmentCipher resolve(String name) {
        boolean named = name != null && !name.isBlank();
        String key = named ? name.trim().toLowerCase() : DEFAULT_NAME;
        SegmentCipher cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        SegmentCipher resolved;
        if (named) {
            // getExtension 未命中会回落默认实现（SPI 语义），必须先按名目录校验：
            // 否则「写错了算法名」会被静默当成 aes-gcm，读旧段时解不开却找不到原因
            java.util.Set<String> catalog = ServiceProvider.of(SegmentCipher.class).getExtensions();
            boolean registered = catalog != null && catalog.contains(key.toUpperCase(java.util.Locale.ROOT));
            resolved = registered ? ServiceProvider.of(SegmentCipher.class).getExtension(key) : null;
        } else {
            resolved = defaultCipher();
        }
        if (resolved == null) {
            throw new IllegalStateException("未注册的段加解密算法: " + name
                    + "（请检查 META-INF/extensions/com.chua.common.support.lang.datasource.engine.cipher.SegmentCipher）");
        }
        CACHE.put(key, resolved);
        return resolved;
    }

    /**
     * 取默认实现：优先 {@code @SpiDefault} 解析路径，未命中再按默认名字取。
     *
     * @return 默认实现
     */
    private static SegmentCipher defaultCipher() {
        SegmentCipher byDefault = ServiceProvider.of(SegmentCipher.class).getExtension("");
        if (byDefault != null) {
            return byDefault;
        }
        SegmentCipher named = ServiceProvider.of(SegmentCipher.class).getExtension(DEFAULT_NAME);
        if (named != null) {
            return named;
        }
        // 目录里没有任何实现时直接实例化默认实现：加密是可选能力，不能因索引缺失整表不可用
        return new AesGcmSegmentCipher();
    }
}
