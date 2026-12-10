package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare DNS 记录域门面（便捷层）。
 *
 * <p>DNS 记录的实际 CRUD 实现统一收敛在 {@link ZoneApi}，本门面只做两件事：
 * 按域名解析 Zone 标识，然后把调用委托给 {@link ZoneApi}。避免同一能力出现两份实现。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 *
 * // 按域名直接操作记录（自动解析 Zone）
 * CloudflarePage records = client.dns().listByDomain("example.com", Map.of("type", "A"));
 * client.dns().addByDomain("example.com", Map.of("type", "TXT", "name", "_acme-challenge",
 *         "content", "challenge", "ttl", 300));
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class DnsApi {

    /**
     * Cloudflare API 客户端
     */
    private final CloudflareClient client;

    /**
     * 构造 DNS 门面。
     *
     * @param client Cloudflare 客户端
     */
    public DnsApi(CloudflareClient client) {
        this.client = client;
    }

    /**
     * 按域名解析 Zone 标识。
     *
     * @param zoneName 域名
     * @return Zone 标识
     * @throws IllegalStateException 域名查不到时抛出
     */
    public String resolveZoneId(String zoneName) {
        if (StringUtils.isEmpty(zoneName)) {
            throw new IllegalArgumentException("zoneName is required");
        }
        CloudflarePage zones = client.page("/zones", Map.of("name", zoneName));
        if (zones.items().isEmpty()) {
            throw new IllegalStateException("未找到区域: " + zoneName);
        }
        Object id = zones.items().getFirst().get("id");
        if (id == null) {
            throw new IllegalStateException("区域响应缺少 id: " + zoneName);
        }
        return id.toString();
    }

    /**
     * 列出某 Zone 的 DNS 记录。
     *
     * @param zoneId Zone 标识
     * @param params 查询参数
     * @return 分页结果
     */
    public CloudflarePage list(String zoneId, Map<String, String> params) {
        return client.zones().listDnsRecords(zoneId, params);
    }

    /**
     * 列出某 Zone 的全部 DNS 记录（自动翻页聚合）。
     *
     * @param zoneId Zone 标识
     * @param params 查询参数（可空）
     * @return 全部 DNS 记录
     */
    public List<Map<String, Object>> listAll(String zoneId, Map<String, String> params) {
        return client.zones().listAllDnsRecords(zoneId, params);
    }

    /**
     * 按域名列出 DNS 记录（自动解析 Zone）。
     *
     * @param domain 域名
     * @param params 查询参数
     * @return 分页结果
     */
    public CloudflarePage listByDomain(String domain, Map<String, String> params) {
        return list(resolveZoneId(domain), params);
    }

    /**
     * 按域名列出全部 DNS 记录（自动解析 Zone）。
     *
     * @param domain 域名
     * @param params 查询参数（可空）
     * @return 全部 DNS 记录
     */
    public List<Map<String, Object>> listAllByDomain(String domain, Map<String, String> params) {
        return listAll(resolveZoneId(domain), params);
    }

    /**
     * 取单条 DNS 记录。
     *
     * @param zoneId   Zone 标识
     * @param recordId 记录标识
     * @return 记录映射
     */
    public Map<String, Object> get(String zoneId, String recordId) {
        return client.zones().getDnsRecord(zoneId, recordId);
    }

    /**
     * 新增 DNS 记录。
     *
     * @param zoneId  Zone 标识
     * @param payload 记录参数
     * @return 新建记录映射
     */
    public Map<String, Object> add(String zoneId, Object payload) {
        return client.zones().addDnsRecord(zoneId, payload);
    }

    /**
     * 按域名新增 DNS 记录（自动解析 Zone）。
     *
     * @param domain  域名
     * @param payload 记录参数
     * @return 新建记录映射
     */
    public Map<String, Object> addByDomain(String domain, Object payload) {
        return add(resolveZoneId(domain), payload);
    }

    /**
     * 更新 DNS 记录（全量）。
     *
     * @param zoneId   Zone 标识
     * @param recordId 记录标识
     * @param payload  更新参数
     * @return 更新后的记录映射
     */
    public Map<String, Object> update(String zoneId, String recordId, Object payload) {
        return client.zones().updateDnsRecord(zoneId, recordId, payload);
    }

    /**
     * 部分更新 DNS 记录。
     *
     * @param zoneId   Zone 标识
     * @param recordId 记录标识
     * @param payload  更新参数
     * @return 更新后的记录映射
     */
    public Map<String, Object> patch(String zoneId, String recordId, Object payload) {
        return client.zones().patchDnsRecord(zoneId, recordId, payload);
    }

    /**
     * 删除 DNS 记录。
     *
     * @param zoneId   Zone 标识
     * @param recordId 记录标识
     */
    public void delete(String zoneId, String recordId) {
        client.zones().deleteDnsRecord(zoneId, recordId);
    }
}
