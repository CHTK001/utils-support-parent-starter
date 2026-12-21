package com.chua.redis.support.engine;

import com.chua.common.support.lang.datasource.engine.cdc.CdcCapability;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEngine;
import com.chua.common.support.lang.datasource.engine.cdc.CdcEvent;
import com.chua.common.support.lang.datasource.engine.cdc.CdcHandler;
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
 * <p>订阅 {@code __keyevent@0__*} 的 set/del/expire 等键事件后回查当前值，
 * 归一为 {@link CdcEvent}。前置条件：服务端需开启 {@code notify-keyspace-events}（至少含 {@code E} 与所需事件类别；例如 GET/SET/DEL/EXPIRE 需 {@code Egx}），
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
            boolean hasKeyEvents = conf.contains("E") || conf.contains("A");
            boolean hasRequiredEventTypes = conf.contains("g") || conf.contains("A");
            List<CdcCapability.Check> checks = List.of(
                    new CdcCapability.Check("notify-keyspace-events(E)", hasKeyEvents, conf, "含 E 或 A"),
                    new CdcCapability.Check("notify-keyspace-events(g)", hasRequiredEventTypes, conf,
                            "含 g 或 A（通用写事件）"));
            if (hasKeyEvents && hasRequiredEventTypes) {
                return CdcCapability.available(kind(), "Redis 键空间通知已开启", checks);
            }
            return CdcCapability.unavailable("Redis 键空间通知未覆盖键事件",
                     List.of("notify-keyspace-events=" + conf),
                    List.of("至少配置 notify-keyspace-events Egx；若需其他命令类别，按 Redis notify-keyspace-events 文档补齐"),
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
        String[] channels = keyspaceChannels();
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
                String op = switch (event) {
                    case "set", "setrange", "incrby", "hset", "lpush", "rpush", "sadd", "zadd" -> "INSERT";
                    case "del", "expire", "evicted" -> "DELETE";
                    default -> "UPDATE";
                };
                Map<String, Object> after = new LinkedHashMap<>();
                try (Jedis jedis = pool.getResource()) {
                    String v = jedis.get(key);
                    if (v != null) {
                        after.put("value", v);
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

    private String[] keyspaceChannels() {
        // keyevent 通道覆盖 0-15 库最常用的 db0；全库订阅需按库展开，默认 db0 与单库部署一致
        return new String[]{"__keyevent@0__*"};
    }

    private JedisPool poolFrom(String jdbcUrl, String username, String password) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return new JedisPool("127.0.0.1", 6379);
        }
        String url = jdbcUrl.trim();
        if (url.startsWith("redis://") || url.startsWith("rediss://")) {
            return new JedisPool(url);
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
