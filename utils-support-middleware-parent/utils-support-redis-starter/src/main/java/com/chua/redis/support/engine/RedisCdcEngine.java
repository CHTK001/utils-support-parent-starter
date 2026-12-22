package com.chua.redis.support.engine;

import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
import com.chua.redis.support.client.RedisUri;
import lombok.extern.slf4j.Slf4j;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPubSub;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Redis 键空间 CDC 引擎（{@link CdcEngine} 实现，SPI 别名 {@code redis}）。
 *
 * <p>订阅所选逻辑库的 {@code __keyevent@<db>__*} set/del/expire 等键事件后回查当前值，
 * 归一为 {@link CdcEvent}。前置条件：服务端需开启 {@code notify-keyspace-events}（至少含 {@code E} 与所需类别；{@code EA} 覆盖全部类别），
 * 未开启时探针返回不可用并给出配置建议，不默默订阅不到事件假装就绪。</p>
 * <p>键空间 Pub/Sub 不保留历史事件，因此不支持 CDC 位点恢复：非空 {@code fromPosition} 会明确拒绝，
 * {@link #position()} 返回 null。它是尽力实时事件源，不提供数据库 CDC 的断线补读保证。</p>
 *
 * <p>Valkey 协议同源：{@code ValkeyCdcEngine} 只换 SPI 名与 kind，整类复用本实现。</p>
 */
@Slf4j
public class RedisCdcEngine implements CdcEngine {

    private volatile JedisPubSub pubSub;
    private volatile Thread worker;
    /**
     * 构造（无参，供 SPI 按名取用；订阅时经 subscribe 的连接参数或 {@link #setPool} 注入池）。
     */
    public RedisCdcEngine() {
    }

    @Override
    public String kind() {
        return "redis-keyspace";
    }

    @Override
    public boolean supports(String protocol) {
        return protocol != null && ("redis".equalsIgnoreCase(protocol.trim())
                || "valkey".equalsIgnoreCase(protocol.trim()));
    }

    @Override
    public CdcCapability probe(String jdbcUrl, String username, String password, Map<String, Object> options) {
        // jdbcUrl 形态 redis://[user[:pass]@]host:port —— 复用 Jedis URI 解析
        JedisPool pool = poolFrom(jdbcUrl, username, password);
        try (Jedis jedis = pool.getResource()) {
            String conf = jedis.configGet("notify-keyspace-events").getOrDefault("notify-keyspace-events", "");
            boolean hasKeyEvents = hasKeyeventChannel(conf);
            boolean hasRequiredEventTypes = hasSupportedMutationCategories(conf);
            List<CdcCapability.Check> checks = List.of(
                    new CdcCapability.Check("notify-keyspace-events(E)", hasKeyEvents, conf, "含 E 或 A"),
                    new CdcCapability.Check("notify-keyspace-events(categories)", hasRequiredEventTypes, conf,
                            "含 g、$、h、l、s、z、x、e 全部类别或 A"));
            if (hasKeyEvents && hasRequiredEventTypes) {
                return CdcCapability.available(kind(), "Redis 键空间通知已开启", checks);
            }
            return CdcCapability.unavailable("Redis 键空间通知未覆盖键事件",
                     List.of("notify-keyspace-events=" + conf),
                    List.of("配置 notify-keyspace-events EA，或同时启用 E、g、$、h、l、s、z、x、e"),
                    checks);
        } catch (RuntimeException e) {
            return CdcCapability.unavailable("无法建立连接，CDC 可用性未知",
                    List.of(String.valueOf(e.getMessage())),
                    List.of("先确认服务端可达、口令正确，再重新探测"), List.of());
        } finally {
            pool.close();
        }
    }

    @Override
    public synchronized void subscribe(String jdbcUrl, String username, String password,
                                       Set<String> tables, String fromPosition, CdcHandler handler) throws Exception {
        if (handler == null) {
            throw new IllegalArgumentException("事件回调不能为空");
        }
        if (fromPosition != null && !fromPosition.isBlank()) {
            throw new IllegalArgumentException("Redis 键空间 Pub/Sub 不支持位点续读；事件不持久化，无法恢复 fromPosition");
        }
        stop();
        JedisPool pool = poolFrom(jdbcUrl, username, password);
        Set<String> wanted = tables == null ? Set.of() : Set.copyOf(tables);
        String[] channels = keyspaceChannels(databaseOf(jdbcUrl));
        JedisPubSub sub = new JedisPubSub() {
            @Override
            public void onPMessage(String pattern, String channel, String message) {
                // channel: __keyevent@<db>__<event> 或 __keyevent@<db>__:set（Jedis 实际为单冒号分隔），
                // 按最后一个 ':' 切分事件名，避免按 "__" 切时找不到分隔符越界打死订阅线程
                int sep = channel.lastIndexOf(':');
                String event = sep >= 0 ? channel.substring(sep + 1) : channel;
                String key = message;
                if (!wanted.isEmpty() && !wanted.contains(key)) {
                    return;
                }
                // Keyevent 不携带写前状态，无法判断写操作是首次创建还是覆盖；仅明确删除/过期映射 DELETE。
                String op = operationOf(event);
                Map<String, Object> after = new LinkedHashMap<>();
                try (Jedis jedis = pool.getResource()) {
                    Object value = switch (event) {
                        case "hset", "hmset", "hdel", "hincrby", "hincrbyfloat" -> jedis.hgetAll(key);
                        case "lpush", "rpush", "lpushx", "rpushx", "lpop", "rpop", "lrem", "lset" -> jedis.lrange(key, 0, -1);
                        case "sadd", "srem", "spop", "smove" -> jedis.smembers(key);
                        case "zadd", "zrem", "zincrby", "zpopmin", "zpopmax" -> jedis.zrangeWithScores(key, 0, -1);
                        default -> jedis.get(key);
                    };
                    if (value != null) {
                        after.put("value", value);
                    }
                } catch (RuntimeException e) {
                    log.debug("[redis-cdc] 回查键值失败 key={}: {}", key, e.getMessage());
                }
                // 库名取 '@' 与其后第一个 ':' 之间（__keyevent 头部的 "__" 不在此区间内）
                String db = "";
                int at = channel.indexOf('@');
                if (at >= 0) {
                    int colon = channel.indexOf(':', at);
                    db = colon > at + 1 ? channel.substring(at + 1, colon) : channel.substring(at + 1);
                }
                try {
                    handler.handle(new CdcEvent(op, db, key, Map.of(), after, System.currentTimeMillis(), channel + "=" + key));
                } catch (Exception e) {
                    log.error("[redis-cdc] 事件回调失败 key={}: {}", key, e.getMessage(), e);
                }
            }
        };
        pubSub = sub;
        Thread t = new Thread(() -> {
            try (Jedis jedis = pool.getResource()) {
                jedis.psubscribe(sub, channels);
            } catch (RuntimeException e) {
                log.warn("[redis-cdc] 订阅线程退出: {}", e.getMessage());
            } finally {
                pool.close();
            }
        }, "redis-cdc-subscribe");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    @Override
    public synchronized void stop() {
        JedisPubSub sub = pubSub;
        pubSub = null;
        if (sub != null) {
            try {
                sub.unsubscribe();
            } catch (RuntimeException e) {
                log.debug("[redis-cdc] 取消订阅失败: {}", e.getMessage());
            }
        }
        Thread t = worker;
        worker = null;
        if (t != null) {
            t.interrupt();
        }
    }

    @Override
    public String position() {
        // Pub/Sub 通知无服务器端游标；channel/key 仅是事件标识，不可用于续读。
        return null;
    }

    private String[] keyspaceChannels(int database) {
        // Redis 的通知按逻辑库分频道，只订阅连接串选定的 DB。
        return new String[]{"__keyevent@" + database + "__*"};
    }

    static String operationOf(String event) {
        return switch (event) {
            case "del", "unlink", "expired", "evicted" -> "DELETE";
            default -> "UPDATE";
        };
    }

    static boolean hasKeyeventChannel(String config) {
        return config != null && (config.contains("E") || config.contains("A"));
    }

    static boolean hasSupportedMutationCategories(String config) {
        if (config == null) {
            return false;
        }
        return config.contains("A")
                || (config.contains("g") && config.contains("$") && config.contains("h")
                && config.contains("l") && config.contains("s") && config.contains("z")
                && config.contains("x") && config.contains("e"));
    }

    static int databaseOf(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return 0;
        }
        String value = jdbcUrl.trim();
        if (value.startsWith("redis://") || value.startsWith("rediss://") || value.startsWith("valkey://")) {
            return RedisUri.of(value).database();
        }
        return 0;
    }

    private JedisPool poolFrom(String jdbcUrl, String username, String password) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return new JedisPool("127.0.0.1", 6379);
        }
        String url = jdbcUrl.trim();
        if (url.startsWith("redis://") || url.startsWith("rediss://") || url.startsWith("valkey://")) {
            String jedisUri = url.startsWith("valkey://") ? "redis://" + url.substring("valkey://".length()) : url;
            if (username != null && !username.isBlank() || password != null && !password.isBlank()) {
                RedisUri parsed = RedisUri.of(jedisUri);
                return new JedisPool(new redis.clients.jedis.HostAndPort(parsed.host(), parsed.port()),
                        redis.clients.jedis.DefaultJedisClientConfig.builder()
                                .user(username == null || username.isBlank() ? parsed.username() : username)
                                .password(password == null || password.isBlank() ? parsed.password() : password)
                                .database(parsed.database())
                                .ssl(parsed.tls())
                                .build());
            }
            return new JedisPool(jedisUri);
        }
        int colon = url.lastIndexOf(':');
        if (colon > 0) {
            String host = url.substring(0, colon);
            int port = Integer.parseInt(url.substring(colon + 1));
            return new JedisPool(host, port);
        }
        return new JedisPool(url, 6379);
    }
}
