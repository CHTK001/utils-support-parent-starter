package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;

import java.util.Map;

/**
 * Cloudflare 缓存与 Zone 配置域门面。
 *
 * <p>缓存清理与 Zone 配置的真实实现统一收敛在 {@link ZoneApi}
 * （{@code purgeCache} / {@code purgeAllCache} / {@code settings} / {@code getSetting} /
 * {@code patchSetting}），本门面只提供按「缓存」语义组织的调用入口，
 * 不重复定义请求路径。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * CacheApi cache = client.cache();
 *
 * cache.purgeEverything(zoneId);
 * cache.purgeUrls(zoneId, List.of("https://example.com/a.png"));
 * cache.developmentMode(zoneId, "on");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class CacheApi {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 Cache 门面。
    *
    * @param client Cloudflare 客户端
    */
    public CacheApi(CloudflareClient client) {
        this.client = client;
    }

    /**
    * 清理 Zone 全部缓存。
    *
    * @param zoneId Zone 标识
    */
    public void purgeEverything(String zoneId) {
        client.zones().purgeAllCache(zoneId);
    }

    /**
    * 按 URL 清理缓存。
    *
    * @param zoneId Zone 标识
    * @param urls   要清理的 URL 列表（单次上限由 Cloudflare 约束，见官方文档）
    */
    public void purgeUrls(String zoneId, java.util.List<String> urls) {
        client.zones().purgeCache(zoneId, Map.of("files", urls));
    }

    /**
    * 按主机名清理缓存。
    *
    * @param zoneId Zone 标识
    * @param hosts  主机名列表
    */
    public void purgeHosts(String zoneId, java.util.List<String> hosts) {
        client.zones().purgeCache(zoneId, Map.of("hosts", hosts));
    }

    /**
    * 按前缀清理缓存。
    *
    * @param zoneId  Zone 标识
    * @param prefixes 前缀列表
    */
    public void purgePrefixes(String zoneId, java.util.List<String> prefixes) {
        client.zones().purgeCache(zoneId, Map.of("prefixes", prefixes));
    }

    /**
    * 按标签清理缓存。
    *
    * @param zoneId Zone 标识
    * @param tags   缓存标签列表
    */
    public void purgeTags(String zoneId, java.util.List<String> tags) {
        client.zones().purgeCache(zoneId, Map.of("tags", tags));
    }

    /**
    * 读取开发模式配置。
    *
    * @param zoneId Zone 标识
    * @return 配置映射
    */
    public Map<String, Object> getDevelopmentMode(String zoneId) {
        return client.zones().getSetting(zoneId, "development_mode");
    }

    /**
    * 设置开发模式（{@code on} / {@code off}）。
    *
    * @param zoneId Zone 标识
    * @param value  {@code on} 或 {@code off}
    * @return 更新后的配置映射
    */
    public Map<String, Object> developmentMode(String zoneId, String value) {
        return client.zones().patchSetting(zoneId, "development_mode", Map.of("value", value));
    }

    /**
    * 读取缓存级别配置。
    *
    * @param zoneId Zone 标识
    * @return 配置映射
    */
    public Map<String, Object> getCacheLevel(String zoneId) {
        return client.zones().getSetting(zoneId, "cache_level");
    }

    /**
    * 设置缓存级别（如 {@code aggressive} / {@code basic} / {@code simplified}）。
    *
    * @param zoneId Zone 标识
    * @param value  缓存级别
    * @return 更新后的配置映射
    */
    public Map<String, Object> cacheLevel(String zoneId, String value) {
        return client.zones().patchSetting(zoneId, "cache_level", Map.of("value", value));
    }

    /**
    * 读取浏览器缓存 TTL 配置。
    *
    * @param zoneId Zone 标识
    * @return 配置映射
    */
    public Map<String, Object> getBrowserCacheTtl(String zoneId) {
        return client.zones().getSetting(zoneId, "browser_cache_ttl");
    }

    /**
    * 设置浏览器缓存 TTL。
    *
    * @param zoneId Zone 标识
    * @param ttl    秒数
    * @return 更新后的配置映射
    */
    public Map<String, Object> browserCacheTtl(String zoneId, int ttl) {
        return client.zones().patchSetting(zoneId, "browser_cache_ttl", Map.of("value", ttl));
    }
}
