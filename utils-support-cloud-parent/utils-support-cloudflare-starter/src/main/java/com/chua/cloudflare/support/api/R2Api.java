package com.chua.cloudflare.support.api;

import com.chua.cloudflare.support.CloudflareClient;
import com.chua.cloudflare.support.CloudflareConfig;
import com.chua.cloudflare.support.CloudflarePage;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.utils.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * Cloudflare R2 对象存储域门面。
 *
 * <p>覆盖 R2 桶的元数据管理（列表 / 创建 / 详情 / 更新 / 删除）。
 * 对象级操作（上传/下载/列举对象）走 R2 的 S3 兼容接口，不在本门面内，
 * 需要时可直接用 {@code client.call} 拼接 S3 端点或使用独立 R2 SDK。</p>
 *
 * <pre>{@code
 * CloudflareClient client = new CloudflareClient(config);
 * R2Api r2 = client.r2();
 *
 * // 列出桶
 * CloudflarePage buckets = r2.listBuckets();
 *
 * // 建桶
 * Map<String, Object> bucket = r2.createBucket(Map.of("name", "my-bucket"));
 *
 * // 删桶
 * r2.deleteBucket("my-bucket");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class R2Api {

    /**
    * Cloudflare API 客户端
    */
    private final CloudflareClient client;

    /**
    * 构造 R2 门面。
    *
    * @param client Cloudflare 客户端
    */
    public R2Api(CloudflareClient client) {
        this.client = client;
    }

    /**
    * R2 桶基础路径（{@code /accounts/{account_id}/r2/buckets}）。
    *
    * @return 桶基础路径
    * @throws IllegalStateException accountId 未配置时抛出
    */
    private String bucketBasePath() {
        CloudflareConfig config = client.getConfig();
        String accountId = config.getAccountId();
        if (StringUtils.isEmpty(accountId)) {
            throw new IllegalStateException("CloudflareConfig.accountId is not configured");
        }
        return "/accounts/" + accountId + "/r2/buckets";
    }

    /**
    * 列出 R2 桶。
    *
    * <p>R2 列表端点的 {@code result} 是 {@code {"buckets": [...]}}，结果数组嵌在
    * {@code buckets} 字段里，因此按字段取数组。</p>
    *
    * @param params 查询参数：{@code name_contains}、{@code start_after}、{@code per_page}、
    *               {@code order}、{@code direction}、{@code cursor}
    * @return 分页结果
    */
    public CloudflarePage listBuckets(Map<String, String> params) {
        return client.page(bucketBasePath(), params, "buckets");
    }

    /**
    * 列出全部 R2 桶（自动翻页聚合）。
    *
    * @param params 查询参数（可空）
    * @return 全部桶
    */
    public List<Map<String, Object>> listAllBuckets(Map<String, String> params) {
        return client.listAll(bucketBasePath(), params, "buckets");
    }

    /**
    * 取单个 R2 桶。
    *
    * @param bucketName 桶名
    * @return 桶映射
    */
    public Map<String, Object> getBucket(String bucketName) {
        return asMap(client.get(bucketBasePath() + "/" + bucketName));
    }

    /**
    * 创建 R2 桶。
    *
    * @param payload 创建参数：{@code name}、{@code location}、{@code storage_class}、
    *                {@code jurisdiction}
    * @return 新建桶映射
    */
    public Map<String, Object> createBucket(Object payload) {
        return asMap(client.post(bucketBasePath(), payload));
    }

    /**
    * 更新 R2 桶配置。
    *
    * @param bucketName 桶名
    * @param payload    更新参数
    * @return 更新后的桶映射
    */
    public Map<String, Object> updateBucket(String bucketName, Object payload) {
        return asMap(client.patch(bucketBasePath() + "/" + bucketName, payload));
    }

    /**
    * 删除 R2 桶。
    *
    * @param bucketName 桶名
    */
    public void deleteBucket(String bucketName) {
        client.delete(bucketBasePath() + "/" + bucketName);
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
