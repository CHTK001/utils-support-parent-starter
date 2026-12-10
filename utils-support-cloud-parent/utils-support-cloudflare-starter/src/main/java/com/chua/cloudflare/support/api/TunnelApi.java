package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflareConfig;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare Tunnel（Zero Trust Connector）域门面。
 *
 * <p>覆盖 Cloudflare Tunnel 的列表 / 详情 / 创建 / 删除与远端配置读取。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * TunnelApi tunnels = client.tunnels();
 *
 * CloudflarePage list = tunnels.list();
 * Map<String, Object> tunnel = tunnels.create(Map.of("name", "blog", "config_src", "cloudflare"));
 * tunnels.delete(tunnel.get("id").toString());
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class TunnelApi {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 Tunnel 门面。
    *
    * @param client Cloudflare 客户端
    */
    public TunnelApi(CloudflareClient client) {
        this.client = client;
    }

    /**
    * Tunnel 基础路径（{@code /accounts/{account_id}/cfd_tunnel}）。
    *
    * @return Tunnel 基础路径
    * @throws IllegalStateException accountId 未配置时抛出
    */
    private String tunnelBasePath() {
        CloudflareConfig config = client.getConfig();
        String accountId = config.getAccountId();
        if (StringUtils.isEmpty(accountId)) {
            throw new IllegalStateException("CloudflareConfig.accountId is not configured");
        }
        return "/accounts/" + accountId + "/cfd_tunnel";
    }

    /**
    * 列出 Cloudflare Tunnels。
    *
    * @param params 查询参数：{@code name}、{@code status}、{@code uuid}、{@code page}、
    *               {@code per_page}、{@code is_deleted}
    * @return 分页结果
    */
    public CloudflarePage list(Map<String, String> params) {
        return client.page(tunnelBasePath(), params);
    }

    /**
    * 列出全部 Cloudflare Tunnels（自动翻页聚合）。
    *
    * @param params 查询参数（可空）
    * @return 全部 Tunnel
    */
    public List<Map<String, Object>> listAll(Map<String, String> params) {
        return client.listAll(tunnelBasePath(), params);
    }

    /**
    * 取单个 Cloudflare Tunnel。
    *
    * @param tunnelId Tunnel UUID
    * @return Tunnel 映射
    */
    public Map<String, Object> get(String tunnelId) {
        return asMap(client.get(tunnelBasePath() + "/" + tunnelId));
    }

    /**
    * 创建 Cloudflare Tunnel。
    *
    * @param payload 创建参数：{@code name}、{@code config_src}、{@code metadata}
    * @return 新建 Tunnel 映射
    */
    public Map<String, Object> create(Object payload) {
        return asMap(client.post(tunnelBasePath(), payload));
    }

    /**
    * 删除 Cloudflare Tunnel。
    *
    * @param tunnelId Tunnel UUID
    */
    public void delete(String tunnelId) {
        client.delete(tunnelBasePath() + "/" + tunnelId);
    }

    /**
    * 读取 Tunnel 的远端配置。
    *
    * @param tunnelId Tunnel UUID
    * @return 配置映射
    */
    public Map<String, Object> getConfigurations(String tunnelId) {
        return asMap(client.get(tunnelBasePath() + "/" + tunnelId + "/configurations"));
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
