package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflareConfig;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.json.Json;
import com.chua.common.support.network.client.MultipartBody;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare Workers 域门面。
 *
 * <p>覆盖 Worker 脚本（列表 / 详情 / 上传 / 删除 / 替换内容）与 Worker 路由
 * （列表 / 创建 / 删除）。脚本上传走 {@code multipart/form-data}。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * WorkersApi workers = client.workers();
 *
 * // 列出脚本
 * CloudflarePage scripts = workers.listScripts();
 *
 * // 上传模块脚本
 * Map<String, Object> metadata = Map.of("main_module", "index.mjs");
 * workers.uploadScript("my-worker", metadata,
 *     List.of(new WorkerFile("index.mjs", "export default {}", "application/javascript+module")));
 *
 * // 路由
 * workers.listRoutes(zoneId);
 * workers.createRoute(zoneId, Map.of("pattern", "example.com/*", "script", "my-worker"));
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class WorkersApi {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 Workers 门面。
    *
    * @param client Cloudflare 客户端
    */
    public WorkersApi(CloudflareClient client) {
        this.client = client;
    }

    /**
    * 脚本管理基础路径（{@code /accounts/{account_id}/workers/scripts}）。
    *
    * @return 脚本基础路径
    * @throws IllegalStateException accountId 未配置时抛出
    */
    private String scriptBasePath() {
        CloudflareConfig config = client.getConfig();
        String accountId = config.getAccountId();
        if (StringUtils.isEmpty(accountId)) {
            throw new IllegalStateException("CloudflareConfig.accountId is not configured");
        }
        return "/accounts/" + accountId + "/workers/scripts";
    }

    /**
    * 列出 Worker 脚本。
    *
    * @param params 查询参数：{@code tags}
    * @return 分页结果
    */
    public CloudflarePage listScripts(Map<String, String> params) {
        return client.page(scriptBasePath(), params);
    }

    /**
    * 列出全部 Worker 脚本（自动翻页聚合）。
    *
    * @param params 查询参数（可空）
    * @return 全部脚本
    */
    public List<Map<String, Object>> listAllScripts(Map<String, String> params) {
        return client.listAll(scriptBasePath(), params);
    }

    /**
    * 搜索 Worker 脚本。
    *
    * @param params 查询参数：{@code id}、{@code name}、{@code page}、{@code per_page} 等
    * @return 脚本映射
    */
    public Map<String, Object> searchScripts(Map<String, String> params) {
        return asMap(client.get("/accounts/" + client.getConfig().getAccountId()
                + "/workers/scripts-search", params));
    }

    /**
    * 取单个 Worker 脚本详情。
    *
    * @param scriptName 脚本名
    * @return 脚本映射
    */
    public Map<String, Object> getScript(String scriptName) {
        return asMap(client.get(scriptBasePath() + "/" + scriptName));
    }

    /**
    * 上传（更新）Worker 脚本，multipart/form-data 形态。
    *
    * <p>请求体由 {@code metadata} 字段（JSON 字符串）与若干文件部件组成，
    * 元数据中的 {@code main_module} / {@code body_part} 指明入口文件。</p>
    *
    * @param scriptName 脚本名
    * @param metadata   元数据（含 {@code main_module}、{@code bindings} 等）
    * @param files      脚本文件列表
    * @return 上传后的脚本映射
    */
    public Map<String, Object> uploadScript(String scriptName, Map<String, Object> metadata,
                                            List<WorkerFile> files) {
        MultipartBody body = new MultipartBody();
        body.addField("metadata", Json.toJson(metadata == null ? Map.of() : metadata));
        if (files != null) {
            for (WorkerFile file : files) {
                body.addFile(file.name(), file.content(), file.contentType(), file.name());
            }
        }
        Object result = client.callMultipart(
                com.chua.cloudflare.support.CloudflareRequest.of(
                        com.chua.common.support.network.http.HttpMethod.PUT,
                        scriptBasePath() + "/" + scriptName),
                body);
        return asMap(result);
    }

    /**
    * 替换 Worker 脚本内容（不动配置与元数据）。
    *
    * @param scriptName 脚本名
    * @param metadata   元数据（含 {@code main_module} / {@code body_part}）
    * @param files      脚本文件列表
    * @return 替换结果映射
    */
    public Map<String, Object> replaceScriptContent(String scriptName, Map<String, Object> metadata,
                                                    List<WorkerFile> files) {
        MultipartBody body = new MultipartBody();
        body.addField("metadata", Json.toJson(metadata == null ? Map.of() : metadata));
        if (files != null) {
            for (WorkerFile file : files) {
                body.addFile(file.name(), file.content(), file.contentType(), file.name());
            }
        }
        Object result = client.callMultipart(
                com.chua.cloudflare.support.CloudflareRequest.of(
                        com.chua.common.support.network.http.HttpMethod.PUT,
                        scriptBasePath() + "/" + scriptName + "/content"),
                body);
        return asMap(result);
    }

    /**
    * 删除 Worker 脚本。
    *
    * @param scriptName 脚本名
    */
    public void deleteScript(String scriptName) {
        client.delete(scriptBasePath() + "/" + scriptName);
    }

    /**
    * 列出某 Zone 的 Worker 路由。
    *
    * @param zoneId Zone 标识
    * @return 路由列表
    */
    public List<Map<String, Object>> listRoutes(String zoneId) {
        return asMapList(client.get("/zones/" + zoneId + "/workers/routes"));
    }

    /**
    * 创建 Worker 路由。
    *
    * @param zoneId  Zone 标识
    * @param payload 路由参数：{@code pattern}、{@code script}、{@code custom_filter}
    * @return 新建路由映射
    */
    public Map<String, Object> createRoute(String zoneId, Object payload) {
        return asMap(client.post("/zones/" + zoneId + "/workers/routes", payload));
    }

    /**
    * 删除 Worker 路由。
    *
    * @param zoneId  Zone 标识
    * @param routeId 路由标识
    */
    public void deleteRoute(String zoneId, String routeId) {
        client.delete("/zones/" + zoneId + "/workers/routes/" + routeId);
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

    /**
     * Worker 脚本文件部件。
     *
     * @param name        文件名（作为表单字段名与文件名）
     * @param content     文件内容
     * @param contentType MIME 类型（模块脚本用 {@code application/javascript+module}）
     */
    public record WorkerFile(String name, byte[] content, String contentType) {

        /**
         * 用字符串内容构造文件部件。
         *
         * @param name        文件名
         * @param content     文件内容
         * @param contentType MIME 类型
         * @return 文件部件
         */
        public static WorkerFile of(String name, String content, String contentType) {
            return new WorkerFile(name, content.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    contentType);
        }
    }
}
