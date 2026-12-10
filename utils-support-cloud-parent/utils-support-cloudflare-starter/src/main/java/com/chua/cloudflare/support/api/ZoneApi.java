package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare Zone 域门面。
 *
 * <p>覆盖 Zone 列表 / 详情 / 创建 / 删除，以及 Zone 级 DNS 记录、缓存清理与 Zone 配置。
 * 所有路径均对应 Cloudflare API v4 官方端点。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 *
 * // 列出当前账号下的 Zone
 * CloudflarePage zones = client.zones().list(Map.of("name", "example.com"));
 *
 * // 取单个 Zone
 * Map<String, Object> zone = client.zones().get("023e105f4ecef8ad9ca31a8372d0c353");
 *
 * // 清缓存
 * client.zones().purgeCache("023e105f4ecef8ad9ca31a8372d0c353");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class ZoneApi {

    /**
     * Cloudflare API 客户端
     */
    private final CloudflareClient client;

    /**
     * 构造 Zone 门面。
     *
     * @param client Cloudflare 客户端
     */
    public ZoneApi(CloudflareClient client) {
        this.client = client;
    }

    /**
     * 列出 Zone。
     *
     * @param params 查询参数：{@code name}、{@code status}、{@code type}、{@code account.id}、
     *               {@code account.name}、{@code page}、{@code per_page}、{@code order}、
     *               {@code direction}、{@code match}
     * @return 分页结果
     */
    public CloudflarePage list(Map<String, String> params) {
        return client.page("/zones", params);
    }

    /**
     * 列出全部 Zone（自动翻页聚合）。
     *
     * @param params 查询参数（可空）
     * @return 全部 Zone
     */
    public List<Map<String, Object>> listAll(Map<String, String> params) {
        return client.listAll("/zones", params);
    }

    /**
     * 按域名列出 Zone（最常用入口）。
     *
     * @param name 域名
     * @return 分页结果
     */
    public CloudflarePage listByName(String name) {
        return list(Map.of("name", name));
    }

    /**
     * 按域名列出 Zone（自动翻页聚合）。
     *
     * @param name 域名
     * @return 全部匹配的 Zone
     */
    public List<Map<String, Object>> listAllByName(String name) {
        return listAll(Map.of("name", name));
    }

    /**
     * 取单个 Zone 详情。
     *
     * @param zoneId Zone 标识
     * @return Zone 映射
     */
    public Map<String, Object> get(String zoneId) {
        Object result = client.get("/zones/" + zoneId);
        return asMap(result);
    }

    /**
     * 创建 Zone（加入 Cloudflare）。
     *
     * @param payload 创建参数：{@code name}、{@code type}、{@code account}、{@code pause_type} 等
     * @return 新建 Zone 映射
     */
    public Map<String, Object> create(Object payload) {
        return asMap(client.post("/zones", payload));
    }

    /**
     * 删除 Zone。
     *
     * @param zoneId Zone 标识
     */
    public void delete(String zoneId) {
        client.delete("/zones/" + zoneId);
    }

    /**
     * 列出 Zone 下全部 DNS 记录。
     *
     * @param zoneId Zone 标识
     * @param params 查询参数：{@code type}、{@code name}、{@code page}、{@code per_page} 等
     * @return 分页结果
     */
    public CloudflarePage listDnsRecords(String zoneId, Map<String, String> params) {
        return client.page("/zones/" + zoneId + "/dns_records", params);
    }

    /**
     * 列出 Zone 下全部 DNS 记录（自动翻页聚合）。
     *
     * @param zoneId Zone 标识
     * @param params 查询参数（可空）
     * @return 全部 DNS 记录
     */
    public List<Map<String, Object>> listAllDnsRecords(String zoneId, Map<String, String> params) {
        return client.listAll("/zones/" + zoneId + "/dns_records", params);
    }

    /**
     * 取单条 DNS 记录。
     *
     * @param zoneId   Zone 标识
     * @param recordId DNS 记录标识
     * @return DNS 记录映射
     */
    public Map<String, Object> getDnsRecord(String zoneId, String recordId) {
        return asMap(client.get("/zones/" + zoneId + "/dns_records/" + recordId));
    }

    /**
     * 新增 DNS 记录。
     *
     * @param zoneId  Zone 标识
     * @param payload 记录参数：{@code type}、{@code name}、{@code content}、{@code ttl}、
     *                {@code proxied}、{@code priority} 等
     * @return 新建记录映射
     */
    public Map<String, Object> addDnsRecord(String zoneId, Object payload) {
        return asMap(client.post("/zones/" + zoneId + "/dns_records", payload));
    }

    /**
     * 更新 DNS 记录（全量）。
     *
     * @param zoneId   Zone 标识
     * @param recordId DNS 记录标识
     * @param payload  更新参数
     * @return 更新后的记录映射
     */
    public Map<String, Object> updateDnsRecord(String zoneId, String recordId, Object payload) {
        return asMap(client.put("/zones/" + zoneId + "/dns_records/" + recordId, payload));
    }

    /**
     * 部分更新 DNS 记录。
     *
     * @param zoneId   Zone 标识
     * @param recordId DNS 记录标识
     * @param payload  更新参数
     * @return 更新后的记录映射
     */
    public Map<String, Object> patchDnsRecord(String zoneId, String recordId, Object payload) {
        return asMap(client.patch("/zones/" + zoneId + "/dns_records/" + recordId, payload));
    }

    /**
     * 删除 DNS 记录。
     *
     * @param zoneId   Zone 标识
     * @param recordId DNS 记录标识
     */
    public void deleteDnsRecord(String zoneId, String recordId) {
        client.delete("/zones/" + zoneId + "/dns_records/" + recordId);
    }

    /**
     * 清理 Zone 缓存。
     *
     * @param zoneId Zone 标识
     * @param payload 清理参数：{@code purge_everything}、{@code purge_urls}、{@code purge_hosts} 等
     */
    public void purgeCache(String zoneId, Object payload) {
        client.post("/zones/" + zoneId + "/purge_cache", payload);
    }

    /**
     * 清理 Zone 全部缓存。
     *
     * @param zoneId Zone 标识
     */
    public void purgeAllCache(String zoneId) {
        purgeCache(zoneId, Map.of("purge_everything", true));
    }

    /**
     * 获取 Zone 全部配置项。
     *
     * @param zoneId Zone 标识
     * @return 配置映射
     */
    public Map<String, Object> settings(String zoneId) {
        return asMap(client.get("/zones/" + zoneId + "/settings"));
    }

    /**
     * 获取单个 Zone 配置项。
     *
     * @param zoneId     Zone 标识
     * @param settingName 配置名（如 {@code ssl}、{@code bf}）
     * @return 配置映射
     */
    public Map<String, Object> getSetting(String zoneId, String settingName) {
        return asMap(client.get("/zones/" + zoneId + "/settings/" + settingName));
    }

    /**
     * 更新单个 Zone 配置项。
     *
     * @param zoneId      Zone 标识
     * @param settingName 配置名
     * @param payload     配置值
     * @return 更新后的配置映射
     */
    public Map<String, Object> patchSetting(String zoneId, String settingName, Object payload) {
        return asMap(client.patch("/zones/" + zoneId + "/settings/" + settingName, payload));
    }

    /**
     * 将响应节点安全转为映射。
     *
     * @param result 响应结果
     * @return 映射，非映射时返回空映射
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object result) {
        if (result instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Wraps.<String, Object>linkedMap();
    }
}
