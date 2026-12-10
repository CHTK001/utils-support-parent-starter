package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare 用户与 API Token 域门面。
 *
 * <p>覆盖用户级 API Token 的列表 / 创建 / 删除 / 校验。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * UserApi user = client.user();
 *
 * CloudflarePage tokens = user.listTokens();
 * Map<String, Object> token = user.createToken(Map.of("name", "ci-token",
 *     "policies", List.of(Map.of("effect", "allow", "resources", Map.of("com.cloudflare.api.account.zone.*", "*"),
 *         "permission_groups", List.of(Map.of("name", "Zone Read"))))));
 * user.deleteToken(token.get("id").toString());
 * user.verifyToken();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class UserApi {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 User 门面。
    *
    * @param client Cloudflare 客户端
    */
    public UserApi(CloudflareClient client) {
        this.client = client;
    }

    /**
    * 列出当前用户的 API Token。
    *
    * @param params 查询参数：{@code page}、{@code per_page}、{@code direction}、{@code include_expired}
    * @return 分页结果
    */
    public CloudflarePage listTokens(Map<String, String> params) {
        return client.page("/user/tokens", params);
    }

    /**
    * 列出当前用户的全部 API Token（自动翻页聚合）。
    *
    * @param params 查询参数（可空）
    * @return 全部 Token
    */
    public List<Map<String, Object>> listAllTokens(Map<String, String> params) {
        return client.listAll("/user/tokens", params);
    }

    /**
    * 创建 API Token。
    *
    * <p>注意：创建成功后 Cloudflare 只返回 Token 明文一次，客户端不落库明文；
    * 调用方需在拿到响应时自行保存。</p>
    *
    * @param payload 创建参数：{@code name}、{@code policies}、{@code condition}、{@code lifetime}
    * @return 新建 Token 映射（含 {@code id}，明文仅此一次）
    */
    public Map<String, Object> createToken(Object payload) {
        return asMap(client.post("/user/tokens", payload));
    }

    /**
    * 删除 API Token。
    *
    * @param tokenId Token 标识
    */
    public void deleteToken(String tokenId) {
        client.delete("/user/tokens/" + tokenId);
    }

    /**
    * 校验当前凭据（Token / API Key）是否有效。
    *
    * @return 校验结果映射
    */
    public Map<String, Object> verifyToken() {
        return asMap(client.get("/user/tokens/verify"));
    }

    /**
    * 获取当前用户信息。
    *
    * @return 用户映射
    */
    public Map<String, Object> me() {
        return asMap(client.get("/user"));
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
