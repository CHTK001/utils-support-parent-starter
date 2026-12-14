package com.chua.valkey.support.client;

import com.chua.redis.support.client.RedisClient;
import com.chua.redis.support.engine.RedisReactorEngine;
import com.chua.common.support.spi.annotations.Spi;

/**
 * Valkey 客户端：与 Redis 协议完全兼容（RESP/命令集同源），整类复用
 * {@link RedisClient} 的同步 KvEngine 与响应式 API，本类只换 SPI 名。
 *
 * <p>同步路径走 Jedis（{@link RedisReactorEngine} 内部），响应式路径走
 * Lettuce（{@code reactiveGet/reactivePut} 等），均经同一连接配置；
 * Valkey 服务端无协议差异，故不另写第二份命令实现（否则同一能力两份 = S0）。</p>
 *
 * <pre>{@code
 * KvEngine kv = ServiceProvider.of(KvEngine.class).getExtension("valkey");
 * }</pre>
 */
@Spi("valkey")
public class ValkeyClient extends RedisClient {

    /**
     * 使用默认配置创建 valkey 客户端（127.0.0.1:6379）。
     */
    public ValkeyClient() {
        super();
    }

    /**
     * 使用指定地址创建 valkey 客户端。
     *
     * @param url 连接地址（如 valkey://127.0.0.1:6381，协议名可为 redis://，RESP 同源）
     */
    public ValkeyClient(String url) {
        super(url);
    }

    /**
     * 使用指定地址和密码创建 valkey 客户端。
     *
     * @param url      连接地址
     * @param password 密码（可为 null）
     */
    public ValkeyClient(String url, String password) {
        super(url, password);
    }

    /**
     * 使用已有响应式引擎创建 valkey 客户端（不管理引擎生命周期）。
     *
     * @param engine 已有的响应式引擎实例
     */
    public ValkeyClient(RedisReactorEngine engine) {
        super(engine);
    }
}
