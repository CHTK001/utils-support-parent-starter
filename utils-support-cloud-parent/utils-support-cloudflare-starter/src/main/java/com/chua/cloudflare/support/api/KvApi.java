package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflareConfig;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare KV（Workers KV）键值域门面。
 *
 * <p>覆盖 KV 命名空间管理（列表 / 创建 / 详情 / 删除）与键值读写（键列表、取值、写值、删值、批量写）。
 * 路径对应 Cloudflare API v4 官方端点。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * KvApi kv = client.kv();
 *
 * // 建命名空间
 * Map<String, Object> ns = kv.createNamespace(Map.of("title", "config"));
 * String namespaceId = (String) ns.get("id");
 *
 * // 写值 / 取值 / 删值
 * kv.putValue(namespaceId, "site", Map.of("value", "prod", "expiration", 0));
 * Map<String, Object> value = kv.getValue(namespaceId, "site");
 * kv.deleteValue(namespaceId, "site");
 *
 * // 批量写
 * kv.bulkWrite(namespaceId, List.of(
 *     Map.of("key", "k1", "value", "v1"),
 *     Map.of("key", "k2", "value", "v2")));
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class KvApi {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 KV 门面。
    *
    * @param client Cloudflare 客户端
    */
    public KvApi(CloudflareClient client) {
        this.client = client;
    }

    /**
    * KV 命名空间基础路径（{@code /accounts/{account_id}/storage/kv/namespaces}）。
    *
    * @return 命名空间基础路径
    * @throws IllegalStateException accountId 未配置时抛出
    */
    private String namespaceBasePath() {
        CloudflareConfig config = client.getConfig();
        String accountId = config.getAccountId();
        if (StringUtils.isEmpty(accountId)) {
            throw new IllegalStateException("CloudflareConfig.accountId is not configured");
        }
        return "/accounts/" + accountId + "/storage/kv/namespaces";
    }

    /**
    * 列出 KV 命名空间。
    *
    * @param params 查询参数：{@code page}、{@code per_page}、{@code order}、{@code direction}
    * @return 分页结果
    */
    public CloudflarePage listNamespaces(Map<String, String> params) {
        return client.page(namespaceBasePath(), params);
    }

    /**
    * 列出全部 KV 命名空间（自动翻页聚合）。
    *
    * @param params 查询参数（可空）
    * @return 全部命名空间
    */
    public List<Map<String, Object>> listAllNamespaces(Map<String, String> params) {
        return client.listAll(namespaceBasePath(), params);
    }

    /**
    * 取单个 KV 命名空间。
    *
    * @param namespaceId 命名空间标识
    * @return 命名空间映射
    */
    public Map<String, Object> getNamespace(String namespaceId) {
        return asMap(client.get(namespaceBasePath() + "/" + namespaceId));
    }

    /**
    * 创建 KV 命名空间。
    *
    * @param payload 创建参数：{@code title}、{@code jurisdiction}、{@code mode}
    * @return 新建命名空间映射
    */
    public Map<String, Object> createNamespace(Object payload) {
        return asMap(client.post(namespaceBasePath(), payload));
    }

    /**
    * 删除 KV 命名空间。
    *
    * @param namespaceId 命名空间标识
    */
    public void deleteNamespace(String namespaceId) {
        client.delete(namespaceBasePath() + "/" + namespaceId);
    }

    /**
    * 列出命名空间下全部键（不含值）。
    *
    * @param namespaceId 命名空间标识
    * @param params 查询参数：{@code limit}、{@code prefix}、{@code cursor}
    * @return 分页结果
    */
    public CloudflarePage listKeys(String namespaceId, Map<String, String> params) {
        return client.page(namespaceBasePath() + "/" + namespaceId + "/keys", params);
    }

    /**
    * 列出命名空间下全部键（自动翻页聚合）。
    *
    * @param namespaceId 命名空间标识
    * @param params 查询参数（可空）
    * @return 全部键
    */
    public List<Map<String, Object>> listAllKeys(String namespaceId, Map<String, String> params) {
        return client.listAll(namespaceBasePath() + "/" + namespaceId + "/keys", params);
    }

    /**
    * 取单个键的值。
    *
    * <p>KV 值端点返回原始字节而非 JSON 信封，因此走 {@code getRaw} 直接取响应体字符串。</p>
    *
    * @param namespaceId 命名空间标识
    * @param key 键名
    * @return 键值字符串
    */
    public String getValue(String namespaceId, String key) {
        return client.getRaw(namespaceBasePath() + "/" + namespaceId + "/values/" + key, null);
    }

    /**
    * 写入单个键的值。
    *
    * @param namespaceId 命名空间标识
    * @param key 键名
    * @param payload 值参数：{@code value}、{@code expiration}、{@code expiration_ttl}、{@code metadata}
    */
    public void putValue(String namespaceId, String key, Object payload) {
        client.put(namespaceBasePath() + "/" + namespaceId + "/values/" + key, payload);
    }

    /**
    * 删除单个键。
    *
    * @param namespaceId 命名空间标识
    * @param key 键名
    */
    public void deleteValue(String namespaceId, String key) {
        client.delete(namespaceBasePath() + "/" + namespaceId + "/values/" + key);
    }

    /**
    * 批量写入键值。
    *
    * <p>对应 {@code PUT /accounts/{account_id}/storage/kv/namespaces/{namespace_id}/bulk}，
    * 请求体为键值条目数组本身（每项含 {@code key}、{@code value}，可选 {@code base64}、
    * {@code expiration}、{@code expiration_ttl}、{@code metadata}）。</p>
    *
    * @param namespaceId 命名空间标识
    * @param entries 键值条目列表
    * @return 成功/失败结果映射
    */
    public Map<String, Object> bulkWrite(String namespaceId, List<Map<String, Object>> entries) {
        return asMap(client.put(namespaceBasePath() + "/" + namespaceId + "/bulk", entries));
    }

    /**
    * 批量删除键。
    *
    * <p>对应 {@code POST /accounts/{account_id}/storage/kv/namespaces/{namespace_id}/bulk/delete}，
    * 请求体为 {@code {"keys": [...]}}。</p>
    *
    * @param namespaceId 命名空间标识
    * @param keys 键名列表
    * @return 成功/失败结果映射
    */
    public Map<String, Object> bulkDelete(String namespaceId, List<String> keys) {
        return asMap(client.post(namespaceBasePath() + "/" + namespaceId + "/bulk/delete",
                Map.of("keys", keys)));
    }

    /**
    * 批量读取键值。
    *
    * <p>对应 {@code POST /accounts/{account_id}/storage/kv/namespaces/{namespace_id}/bulk/get}，
    * 请求体为 {@code {"keys": [...]}}。</p>
    *
    * @param namespaceId 命名空间标识
    * @param keys 键名列表
    * @return 键值映射列表
    */
    public List<Map<String, Object>> bulkGet(String namespaceId, List<String> keys) {
        Object result = client.post(namespaceBasePath() + "/" + namespaceId + "/bulk/get",
                Map.of("keys", keys));
        return asMapList(result);
    }

    /**
    * 重命名 KV 命名空间。
    *
    * <p>对应 {@code PUT /accounts/{account_id}/storage/kv/namespaces/{namespace_id}}，
    * 请求体为 {@code {"title": "新名称"}}。</p>
    *
    * @param namespaceId 命名空间标识
    * @param title 新名称
    * @return 更新后的命名空间映射
    */
    public Map<String, Object> renameNamespace(String namespaceId, String title) {
        return asMap(client.put(namespaceBasePath() + "/" + namespaceId, Map.of("title", title)));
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

    /**
    * 将响应节点安全转为映射列表。
    *
    * @param result 响应结果
    * @return 映射列表
    */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object result) {
        var out = new java.util.ArrayList<Map<String, Object>>();
        if (result instanceof List<?> list) {
            for (var item : list) {
                if (item instanceof Map<?, ?> map) {
                    out.add((Map<String, Object>) map);
                }
            }
        }
        return List.copyOf(out);
    }
}
