package com.chua.valkey.support.cluster;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.redis.support.client.RedisUri;
import com.chua.redis.support.cluster.RedisClusterManager;

/**
 * Valkey 的 {@link com.chua.datasource.support.cluster.ClusterManager} 实现（SPI 别名 {@code valkey}）。
 *
 * <p>Valkey 与 Redis 的集群命令同源（{@code CLUSTER INFO/NODES/FAILOVER} 签名一致），
 * 因此整类复用 {@link RedisClusterManager}，只换 SPI 名与 {@link #type()}；
 * 出现协议差异时在子类覆盖对应方法，不复制实现。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("valkey")
public class ValkeyClusterManager extends RedisClusterManager {

    /**
     * 构造（连接串）。
     *
     * @param uri 形如 {@code valkey://host:6379/0}
     */
    public ValkeyClusterManager(String uri) {
        super(uri);
    }

    /**
     * 构造（已解析的连接参数）。
     *
     * @param target 连接参数
     */
    public ValkeyClusterManager(RedisUri target) {
        super(target);
    }

    @Override
    public String type() {
        return "valkey";
    }
}
