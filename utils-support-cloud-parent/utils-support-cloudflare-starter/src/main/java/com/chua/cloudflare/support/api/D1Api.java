package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflareConfig;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.cloudflare.support.d1.CloudflareD1Engine;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare D1 数据库域门面。
 *
 * <p>覆盖 D1 数据库的元数据管理（列表 / 创建 / 详情 / 更新 / 删除 / 导出），
 * SQL 执行统一委托既有的 {@link CloudflareD1Engine}，不在此处重复实现查询逻辑。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * D1Api d1 = client.d1();
 *
 * // 列出数据库
 * CloudflarePage databases = d1.listDatabases();
 *
 * // 建库
 * Map<String, Object> db = d1.createDatabase(Map.of("name", "my-db"));
 *
 * // SQL 执行（委托 D1 引擎）
 * CloudflareD1Engine engine = d1.engine("my-db");
 * engine.execute("CREATE TABLE IF NOT EXISTS t (id INTEGER PRIMARY KEY)");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class D1Api {

    /**
     * Cloudflare API 客户端
     */
    private final CloudflareClient client;

    /**
     * 构造 D1 门面。
     *
     * @param client Cloudflare 客户端
     */
    public D1Api(CloudflareClient client) {
        this.client = client;
    }

    /**
     * 数据库管理基础路径（{@code /accounts/{account_id}/d1/database}）。
     *
     * @return 管理基础路径
     * @throws IllegalStateException accountId 未配置时抛出
     */
    private String databaseBasePath() {
        CloudflareConfig config = client.getConfig();
        String accountId = config.getAccountId();
        if (StringUtils.isEmpty(accountId)) {
            throw new IllegalStateException("CloudflareConfig.accountId is not configured");
        }
        return "/accounts/" + accountId + "/d1/database";
    }

    /**
     * 列出 D1 数据库。
     *
     * @param params 查询参数：{@code name}、{@code page}、{@code per_page}、{@code fields}
     * @return 分页结果
     */
    public CloudflarePage listDatabases(Map<String, String> params) {
        return client.page(databaseBasePath(), params);
    }

    /**
     * 列出全部 D1 数据库（自动翻页聚合）。
     *
     * @param params 查询参数（可空）
     * @return 全部数据库
     */
    public List<Map<String, Object>> listAllDatabases(Map<String, String> params) {
        return client.listAll(databaseBasePath(), params);
    }

    /**
     * 按名称列出 D1 数据库。
     *
     * @param name 数据库名
     * @return 分页结果
     */
    public CloudflarePage listDatabasesByName(String name) {
        return listDatabases(Map.of("name", name));
    }

    /**
     * 取单个 D1 数据库详情。
     *
     * @param databaseId 数据库标识（UUID）
     * @return 数据库映射
     */
    public Map<String, Object> getDatabase(String databaseId) {
        return asMap(client.get(databaseBasePath() + "/" + databaseId));
    }

    /**
     * 创建 D1 数据库。
     *
     * @param payload 创建参数：{@code name}、{@code jurisdiction}、{@code version}
     * @return 新建数据库映射
     */
    public Map<String, Object> createDatabase(Object payload) {
        return asMap(client.post(databaseBasePath(), payload));
    }

    /**
     * 更新 D1 数据库。
     *
     * @param databaseId 数据库标识
     * @param payload    更新参数
     * @return 更新后的数据库映射
     */
    public Map<String, Object> updateDatabase(String databaseId, Object payload) {
        return asMap(client.patch(databaseBasePath() + "/" + databaseId, payload));
    }

    /**
     * 删除 D1 数据库。
     *
     * @param databaseId 数据库标识
     */
    public void deleteDatabase(String databaseId) {
        client.delete(databaseBasePath() + "/" + databaseId);
    }

    /**
     * 导出 D1 数据库为 SQL 文件（轮询形态）。
     *
     * <p>对应 {@code POST /accounts/{account_id}/d1/database/{database_id}/export}，
     * 请求体固定带 {@code output_format=polling}；完成后 {@code result.signed_url}
     * 给出限时下载地址（1 小时），未完成时需按 {@code at_bookmark} 继续轮询。</p>
     *
     * @param databaseId  数据库标识
     * @param dumpOptions dump 选项（可空）：{@code tables}、{@code no_schema}、
     *                    {@code no_data}、{@code compatibility}（{@code d1} / {@code sqlite3_cli_only}）
     * @return 导出结果映射
     */
    public Map<String, Object> exportDatabase(String databaseId, Map<String, Object> dumpOptions) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("output_format", "polling");
        if (dumpOptions != null && !dumpOptions.isEmpty()) {
            payload.put("dump_options", dumpOptions);
        }
        return asMap(client.post(databaseBasePath() + "/" + databaseId + "/export", payload));
    }

    /**
     * 导出 D1 数据库为 SQL 文件（默认 dump 选项）。
     *
     * @param databaseId 数据库标识
     * @return 导出结果映射
     */
    public Map<String, Object> exportDatabase(String databaseId) {
        return exportDatabase(databaseId, null);
    }

    /**
     * 构造绑定指定数据库的 D1 引擎（SQL 执行）。
     *
     * @param databaseId 数据库标识，传空时使用配置中的 {@code databaseId}
     * @return D1 引擎
     */
    public CloudflareD1Engine engine(String databaseId) {
        return new CloudflareD1Engine(client, databaseId);
    }

    /**
     * 构造使用配置默认数据库的 D1 引擎（SQL 执行）。
     *
     * @return D1 引擎
     */
    public CloudflareD1Engine engine() {
        return new CloudflareD1Engine(client);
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
