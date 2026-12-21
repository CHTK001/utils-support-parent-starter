package com.chua.redis.support.meta;

import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.lang.datasource.meta.MetaForeignKey;
import com.chua.common.support.lang.datasource.meta.MetaIndex;
import com.chua.common.support.lang.datasource.meta.MetaProcedure;
import com.chua.common.support.lang.datasource.meta.MetaSearch;
import com.chua.common.support.lang.datasource.meta.MetaTable;
import com.chua.common.support.lang.datasource.meta.MetaTrigger;
import com.chua.common.support.lang.datasource.meta.MetaUser;
import com.chua.common.support.lang.datasource.meta.MetaView;
import com.chua.datasource.support.meta.DefaultMetaData;
import com.chua.redis.support.engine.RediSearchEngine;
import redis.clients.jedis.JedisPool;

/**
 * Redis redi搜索 元数据入口。
 *
 * <p>除搜索索引外，本类还暴露 Redis 6+ 的 ACL 用户能力（{@link #user()}）：
 * Redis 引擎只持有 {@code JedisPool} 且不保留连接串，故 {@link RedisMetaUser}
 * 直接复用引擎连接池（延迟取用，引擎可能在 {@code meta()} 之后才注册数据源）。</p>
 *
 * <p>Valkey 是 Redis 协议的兼容实现（{@code ValkeyEngine extends RediSearchEngine}），
 * 因此本入口同时覆盖 redis 与 valkey，不需要第二份元数据实现。</p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class RedisSearchMetaData extends DefaultMetaData {

    /**
     * 创建 redis搜索meta数据 实例
     * @param engine engine
     */
    public RedisSearchMetaData(RediSearchEngine engine) {
        super(engine);
    }

    /**
     * 搜索
    */
    @Override
    public MetaSearch search() {
        return new RedisSearchMeta(this, (RediSearchEngine) engine);
    }

    /**
     * 搜索
    */
    @Override
    public MetaSearch search(String indexName) {
        return new RedisSearchMeta(this, (RediSearchEngine) engine);
    }

    /**
     * Redis ACL 用户管理入口。
     *
     * <p>连接池延迟取用：{@code meta()} 可能早于数据源注册被调用，
     * 这里只包一层供给，真正借连接发生在具体操作时。</p>
     *
     * @return 用户管理入口（非 null）
     */
    @Override
    public MetaUser user() {
        RediSearchEngine redisEngine = (RediSearchEngine) engine;
        return new RedisMetaUser(this::requirePool, this::describeEngine);
    }

    /**
     * Redis 支持 ACL 用户管理（Redis 6+）。
     *
     * @return 恒为 true（服务端版本不足时由操作本身给出「需要 Redis 6+」的可读原因）
     */
    @Override
    public boolean supportsUser() {
        return true;
    }

    /**
     * 取当前默认数据源的连接池。
     *
     * @return 连接池
     * @throws IllegalStateException 未注册数据源
     */
    private JedisPool requirePool() {
        RediSearchEngine redisEngine = (RediSearchEngine) engine;
        String name = redisEngine.getDefaultDataSourceName();
        if (name == null) {
            throw new IllegalStateException("Redis 用户管理不可用：引擎尚未注册数据源");
        }
        return redisEngine.getPoolPublic(name);
    }

    /**
     * 脱敏描述当前数据源（不含口令）。
     *
     * @return 描述文本
     */
    private String describeEngine() {
        RediSearchEngine redisEngine = (RediSearchEngine) engine;
        String name = redisEngine.getDefaultDataSourceName();
        return name == null ? "redis" : "redis（datasource=" + name + "）";
    }
}
