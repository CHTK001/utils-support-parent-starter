package com.chua.redis.support.client;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.kv.KvEngine;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.redis.support.engine.RedisReactorEngine;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import com.chua.common.support.utils.StringUtils;

/**
 * Redis 响应式 KV 客户端，同时实现同步 {@link KvEngine} 接口与响应式 API。
 *
 * <p>同步方法通过 {@code Mono.block()} 执行，适用于传统同步场景；
 * 响应式方法直接返回 {@link Mono}/{@link Flux}，适用于 Reactor 响应式流。</p>
 *
 * <p>作为 SPI 扩展注册在 {@code com.chua.common.support.lang.datasource.kv.KvEngine} 下，
 * 键为 {@code "redis"}，可通过 {@code ServiceProvider.of(KvEngine.class).getExtension("redis")} 获取。</p>
 *
 * <h2>使用示例</h2>
 * <pre>{@code
 * // 同步用法（KvEngine 接口）
 * KvEngine engine = ServiceProvider.of(KvEngine.class).getExtension("redis");
 * String value = engine.get("mykey");
 *
 * // 响应式用法（扩展方法）
 * Mono&lt;String&gt; valueMono = ((RedisClient) engine).reactiveGet("mykey");
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.43
 */
@Slf4j
@Getter
@SuppressWarnings("rawtypes")
@Spi("redis")
public class RedisClient implements KvEngine, java.lang.AutoCloseable {

    /**
     * 默认 Redis 连接地址
     */
    private static final String DEFAULT_REDIS_URL = "redis://127.0.0.1:6379";

    /**
     * 默认超时时间（秒）
     */
    private static final long DEFAULT_TIMEOUT_SECONDS = 5;

    /**
     * 底层响应式引擎
     */
    private final RedisReactorEngine engine;

    /**
     * 是否由本客户端创建并持有引擎（决定 close() 是否关闭引擎）
     */
    private final boolean ownsEngine;

    /**
     * 使用默认配置创建 redis客户端。
     * 连接地址为 {@value #DEFAULT_REDIS_URL}。
     */
    public RedisClient() {
        this(DEFAULT_REDIS_URL);
    }

    /**
     * 使用指定地址创建 redis客户端。
     *
     * @param url Redis 连接地址（如 Redis://127.0.0.1:6379）
     */
    public RedisClient(String url) {
        this(url, null);
    }

    /**
     * 使用指定地址和密码创建 redis客户端。
     *
     * @param url      Redis 连接地址
     * @param password 密码（可为 空）
     */
    public RedisClient(String url, String password) {
        this.engine = new RedisReactorEngine();
        this.ownsEngine = true;
        this.engine.addDataSource("default", url, password);
        this.engine.setTimeout(Duration.ofSeconds(DEFAULT_TIMEOUT_SECONDS));
    }

    /**
     * 使用已有引擎创建 redis客户端（不管理引擎生命周期）。
     *
     * @param engine 已有的 redisreactorengine 实例
     */
    public RedisClient(RedisReactorEngine engine) {
        this.engine = engine;
        this.ownsEngine = false;
    }

    /**
     * 创建构建器。
     * @return 构建器的结果
     */
    public static Builder builder() {
        return new Builder();
    }

    // ==================== KvEngine 同步接口实现 ====================

    /**
     * 同步获取键值。
     *
     * @param key 键
     * @return 键对应的值；键不存在时返回 空
     */
    @Override
    public String get(String key) {
        return engine.get(key).block();
    }

    /**
     * 同步写入键值对（永不过期）。
     *
     * @param key   键
     * @param value 值
     */
    @Override
    public void put(String key, String value) {
        if (value == null) {
            delete(key);
            return;
        }
        engine.set(key, value).block();
    }

    /**
     * 当前后端为 Redis，完整支持 TTL 操作。
     *
     * @return 恒为 true
     */
    @Override
    public boolean supportsTtl() {
        return true;
    }

    /**
     * 同步写入带过期时间的键值对。
     *
     * @param key   键
     * @param value 值
     * @param ttl   过期时长
     */
    @Override
    public void put(String key, String value, Duration ttl) {
        if (value == null) {
            delete(key);
            return;
        }
        if (ttl == null || !ttl.isPositive()) {
            throw new IllegalArgumentException("TTL 必须为正时长: " + ttl);
        }
        // SETEX 只接受正秒数，亚秒级 TTL 向上取整到 1 秒
        long seconds = (ttl.toMillis() + 999L) / 1000L;
        engine.setex(key, value, seconds).block();
    }

    /**
     * 同步判断键是否存在。
     *
     * @param key 键
     * @return 存在返回 true
     */
    @Override
    public boolean containsKey(String key) {
        return Boolean.TRUE.equals(engine.exists(key).block());
    }

    /**
     * 同步删除键。
     *
     * @param key 键
     * @return 删除成功返回 true
     */
    @Override
    public boolean delete(String key) {
        return Boolean.TRUE.equals(engine.delete(key).block());
    }

    /**
     * 同步原子递增。
     *
     * @param key 键
     * @return 递增后的最新值
     */
    @Override
    public long incr(String key) {
        Long result = engine.incr(key).block();
        return result != null ? result : 0L;
    }

    /**
     * 同步获取键的剩余生存时间（秒）。
     *
     * @param key 键
     * @return 剩余秒数；键不存在返回 -2，存在但无过期返回 -1
     */
    @Override
    public long ttl(String key) {
        Long result = engine.ttl(key).block();
        return result != null ? result : -2L;
    }

    /**
     * 同步为已存在的键设置过期时间。
     *
     * @param key     键
     * @param seconds 过期秒数
     */
    @Override
    public void expire(String key, long seconds) {
        engine.expire(key, seconds).block();
    }

    /**
     * 单键比较更新脚本；与 spring 侧 {@code RedisKvEngine} 同语义：
     * ARGV[1] 为期望存在性标记，ARGV[5] 非空时以 PX 新过期，为空时保留（KEEPTTL）。
     */
    private static final String COMPARE_AND_SET_SCRIPT = """
            local old = redis.call('GET', KEYS[1])
            if ARGV[1] == '0' then
                if old then return 0 end
            elseif not old or old ~= ARGV[2] then
                return 0
            end
            if ARGV[3] == '0' then
                redis.call('DEL', KEYS[1])
            elseif ARGV[5] ~= '' then
                redis.call('SET', KEYS[1], ARGV[4], 'PX', ARGV[5])
            else
                redis.call('SET', KEYS[1], ARGV[4], 'KEEPTTL')
            end
            return 1
            """;

    @Override
    public boolean supportsCompareAndSet() {
        return true;
    }

    @Override
    public boolean compareAndSet(String key, String expectedValue, String newValue, Duration ttl) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException("键不能为空");
        }
        if (ttl != null && (ttl.isNegative() || ttl.isZero())) {
            throw new IllegalArgumentException("过期时长必须为正时长: " + ttl);
        }
        if (expectedValue == null && newValue != null && ttl == null) {
            throw new IllegalArgumentException("条件创建必须指定过期时长");
        }
        Long result = engine.evalScript(key, COMPARE_AND_SET_SCRIPT,
                expectedValue == null ? "0" : "1",
                expectedValue == null ? "" : expectedValue,
                newValue == null ? "0" : "1",
                newValue == null ? "" : newValue,
                ttl == null ? "" : Long.toString(ttl.toMillis())).block();
        return result != null && result == 1L;
    }

    /**
     * 同步前缀扫描，返回匹配键值对的 映射。
     *
     * @param prefix 键前缀
     * @return 匹配前缀的键值对映射；无匹配时返回空 映射
     */
    @Override
    @SuppressWarnings("unchecked")
    public Map<String, String> findAllByPrefix(String prefix) {
        List<Map.Entry<String, String>> entries = (List) engine.scanKeys(matchPattern(prefix))
                .flatMap(key -> engine.get(key)
                        .map(value -> new AbstractMap.SimpleEntry<>(
                                key, value != null ? value : ""))
                        .onErrorResume(e -> Mono.empty()))
                .collectList()
                .block();
        if (entries == null) {
            return Map.of();
        }
        Map<String, String> result = Wraps.linkedMap();
        for (Map.Entry<String, String> entry : entries) {
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    // ==================== 响应式扩展方法 ====================

    /**
     * 响应式获取键值。
     *
     * @param key 键
     * @return 值 Mono，不存在返回空 Mono
     */
    public Mono<String> reactiveGet(String key) {
        return engine.get(key);
    }

    /**
     * 响应式写入键值对（永不过期）。
     *
     * @param key   键
     * @param value 值
     * @return 完成 Mono
     */
    public Mono<Void> reactiveSet(String key, String value) {
        return engine.set(key, value);
    }

    /**
     * 响应式写入带过期时间的键值对。
     *
     * @param key   键
     * @param value 值
     * @param ttl   过期时长（秒）
     * @return 完成 Mono
     */
    public Mono<Void> reactiveSetex(String key, String value, long ttl) {
        return engine.setex(key, value, ttl);
    }

    /**
     * 响应式判断键是否存在。
     *
     * @param key 键
     * @return 存在返回 Mono.TRUE
     */
    public Mono<Boolean> reactiveExists(String key) {
        return engine.exists(key);
    }

    /**
     * 响应式删除键。
     *
     * @param key 键
     * @return 删除成功返回 Mono.TRUE
     */
    public Mono<Boolean> reactiveDelete(String key) {
        return engine.delete(key);
    }

    /**
     * 响应式原子递增。
     *
     * @param key 键
     * @return 递增后的值 Mono
     */
    public Mono<Long> reactiveIncr(String key) {
        return engine.incr(key);
    }

    /**
     * 响应式原子递减。
     *
     * @param key 键
     * @return 递减后的值 Mono
     */
    public Mono<Long> reactiveDecr(String key) {
        return engine.decr(key);
    }

    /**
     * 响应式获取键的剩余生存时间（秒）。
     *
     * @param key 键
     * @return 剩余秒数 Mono
     */
    public Mono<Long> reactiveTtl(String key) {
        return engine.ttl(key);
    }

    /**
     * 响应式前缀扫描，返回匹配键值对的 Flux。
     *
     * @param prefix 键前缀
     * @return 匹配键值对 Flux
     */
    public Flux<Map.Entry<String, String>> reactiveFindAllByPrefix(String prefix) {
        return engine.scanKeys(matchPattern(prefix))
                .flatMap(key -> engine.get(key)
                        .map(value -> new AbstractMap.SimpleEntry<>(key, value != null ? value : ""))
                        .onErrorResume(e -> Mono.empty()));
    }

    /**
     * 将前缀转换为 Redis MATCH 模式；空前缀表示全量扫描。
     *
     * @param prefix 键前缀（可为空）
     * @return MATCH 模式串
     */
    private static String matchPattern(String prefix) {
        return StringUtils.isEmpty(prefix) ? "*" : prefix + "*";
    }

    /**
     * 响应式执行任意 Redis 命令。
     *
     * @param command Redis 命令字符串（如 "获取 mykey"）
     * @return 结果 Mono
     */
    public Mono<Object> reactiveExecCommand(String command) {
        return engine.execCommand(command);
    }

    /**
     * 响应式批量执行命令（Pipeline 模拟）。
     *
     * @param commands 命令列表，每项为 "CMD 参数1 参数2 ..." 格式
     * @return 结果列表 Flux
     */
    public Flux<Object> reactiveExecBatch(List<String> commands) {
        return engine.execBatch(commands);
    }

    /**
     * 响应式 哈希 获取。
     *
     * @param key   哈希键
     * @param field 字段名
     * @return 字段值 Mono
     */
    public Mono<String> reactiveHget(String key, String field) {
        return engine.hget(key, field);
    }

    /**
     * 响应式 哈希 设置。
     *
     * @param key   哈希键
     * @param field 字段名
     * @param value 字段值
     * @return 完成 Mono
     */
    public Mono<Void> reactiveHset(String key, String field, String value) {
        return engine.hset(key, field, value);
    }

    /**
     * 响应式 哈希 GETALL。
     *
     * @param key 哈希键
     * @return 字段值对 Flux
     */
    public Flux<Map.Entry<String, String>> reactiveHgetall(String key) {
        return engine.hgetall(key);
    }

    /**
     * 响应式 列表 LRANGE。
     *
     * @param key   列表键
     * @param start 起始索引
     * @param end   结束索引
     * @return 元素列表 Flux
     */
    public Flux<String> reactiveLrange(String key, long start, long end) {
        return engine.lrange(key, start, end);
    }

    /**
     * 响应式 设置 SMEMBERS。
     *
     * @param key 集合键
     * @return 成员列表 Flux
     */
    public Flux<String> reactiveSmembers(String key) {
        return engine.smembers(key);
    }

    /**
     * 关闭客户端；仅当引擎由本客户端创建时才释放引擎资源。
     */
    @Override
    public void close() {
        if (ownsEngine) {
            engine.close();
            log.info("RedisClient 已关闭");
        }
    }

    /**
     * redis客户端 构建器。
     *
     * @author CH
     * @since 4.0.0
     */
    public static class Builder {
        /** 主机 */
        private String host = "127.0.0.1";
        /** 端口 */
        private int port = 6379;
        /** 密码 */
        private String password = "";
        /** 库序号 */
        private int database = 0;
        /** 超时毫秒 */
        private long timeoutMs = 5000;

        /**
         * 设置主机。
         * @param host 主机
         * @return this
         */
        public Builder host(String host) {
            this.host = host;
            return this;
        }

        /**
         * 设置端口。
         * @param port 端口
         * @return this
         */
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        /**
         * 设置密码。
         * @param password 密码
         * @return this
         */
        public Builder password(String password) {
            this.password = password;
            return this;
        }

        /**
         * 设置库序号。
         * @param database 库序号
         * @return this
         */
        public Builder database(int database) {
            this.database = database;
            return this;
        }

        /**
         * 设置超时毫秒。
         * @param timeoutMs 超时毫秒
         * @return this
         */
        public Builder timeout(long timeoutMs) {
            this.timeoutMs = timeoutMs;
            return this;
        }

        /**
         * 构建客户端。
         * @return RedisClient 实例
         */
        public RedisClient build() {
            String url = "redis://" + host + ":" + port + "/" + database;
            String pwd = (StringUtils.isEmpty(password)) ? null : password;
            RedisClient client = new RedisClient(url, pwd);
            client.engine.setTimeout(java.time.Duration.ofMillis(timeoutMs));
            return client;
        }
    }
}
