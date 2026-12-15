package com.chua.redis.support.command;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import redis.clients.jedis.Jedis;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RedisCommandHandler} 门户测试：六个命令处理器的真实 Redis 往返。
 *
 * <p>门户入口 = SPI 按命令名（大写）取处理器后 {@code execute(jedis, args)}，
 * 返回受影响/命中数量语义。断言落在业务结论上：注册表、命令名与 SPI 键一致、
 * SET/GET/DEL 真实往返、GET 命中语义（存在 1/不存在 0）、INCR 真实计数、
 * 参数不足显式拒绝、未知命令回 null。</p>
 *
 * <p>连接参数经环境变量 {@code PORTAL_REDIS_HOST/PORT/PASSWORD} 注入（缺省
 * 127.0.0.1:6379 无密码）；未配置可达的 Redis 时整类跳过并标注未实测，
 * 不伪造分组密码之外的结论。探针已在 194 本机 Redis（SSH 隧道回环）真链路验证过
 * SET/GET/DEL/INCR 与参数校验口径。</p>
 */
class RedisCommandHandlerTest {

    private static String host() {
        String value = System.getenv("PORTAL_REDIS_HOST");
        return value == null || value.isBlank() ? "127.0.0.1" : value;
    }

    private static int port() {
        String value = System.getenv("PORTAL_REDIS_PORT");
        return value == null || value.isBlank() ? 6379 : Integer.parseInt(value);
    }

    private static String password() {
        String value = System.getenv("PORTAL_REDIS_PASSWORD");
        return value == null ? "" : value;
    }

    private static Jedis connect() {
        Jedis jedis = null;
        try {
            // Jedis 构造即建连（不是懒连接），异常发生在 ping 之前，必须整体保护
            jedis = new Jedis(host(), port(), 3000);
            if (!password().isBlank()) {
                jedis.auth(password());
            }
            String pong = jedis.ping();
            if (!"PONG".equals(pong)) {
                closeQuietly(jedis);
                Assumptions.assumeTrue(false, "Redis 未就绪（PING=" + pong + "），本类跳过");
            }
            return jedis;
        } catch (org.opentest4j.TestAbortedException e) {
            throw e;
        } catch (RuntimeException e) {
            closeQuietly(jedis);
            Assumptions.assumeTrue(false, "Redis 不可达（" + e.getClass().getSimpleName() + ": " + e.getMessage() + "），本类跳过");
            return null;
        }
    }

    private static void closeQuietly(Jedis jedis) {
        if (jedis == null) {
            return;
        }
        try {
            jedis.close();
        } catch (RuntimeException ignored) {
            // 建连失败的连接关闭本身可能再抛，忽略
        }
    }

    private static String uniqueKey(Jedis jedis) {
        return "portal-test-" + System.currentTimeMillis() + "-" + Thread.currentThread().getId();
    }

    @Test
    void sixCommandsAreRegistered() {
        Set<String> names = ServiceProvider.of(RedisCommandHandler.class).getExtensions();
        for (String name : new String[]{"SET", "GET", "DEL", "HSET", "EXPIRE", "INCR"}) {
            assertTrue(names.contains(name), "注册表必须含 " + name + "，实际 " + names);
            RedisCommandHandler handler = ServiceProvider.of(RedisCommandHandler.class).getExtension(name.toLowerCase());
            assertNotNull(handler, "按小写名取 " + name + " 必须命中（大小写不敏感）");
            assertEquals(name, handler.command(), "command() 必须与 SPI 键一致");
        }
        assertNull(ServiceProvider.of(RedisCommandHandler.class).getExtension("no-such-command"),
                "未知命令必须返回 null");
    }

    @Test
    void setGetDelRoundTripAgainstRealRedis() {
        try (Jedis jedis = connect()) {
            String key = uniqueKey(jedis);
            RedisCommandHandler set = ServiceProvider.of(RedisCommandHandler.class).getExtension("SET");
            RedisCommandHandler get = ServiceProvider.of(RedisCommandHandler.class).getExtension("GET");
            RedisCommandHandler del = ServiceProvider.of(RedisCommandHandler.class).getExtension("DEL");
            RedisCommandHandler incr = ServiceProvider.of(RedisCommandHandler.class).getExtension("INCR");

            assertEquals(1, set.execute(jedis, List.of(key, "hello")));
            assertEquals("hello", jedis.get(key), "SET 必须真实写入");
            assertEquals(1, get.execute(jedis, List.of(key)), "已存在 key 命中语义必须为 1");
            assertEquals(0, get.execute(jedis, List.of(key + "-missing")), "不存在 key 命中语义必须为 0");
            // INCR 的返回值是「加 1 后的新值」（不是受影响行数）：无存量时第一击为 1、第二击为 2；
            // 与 Redis 本体读数逐一对应，避免把残留键的旧值误判成新计数。
            assertEquals(1, incr.execute(jedis, List.of(key + "-n")), "INCR 新键必须从 0 加到 1");
            assertEquals(2, incr.execute(jedis, List.of(key + "-n")), "INCR 第二击必须返回新值 2");
            assertEquals("2", jedis.get(key + "-n"), "INCR 后读数必须与返回值一致");
            assertEquals(1, del.execute(jedis, List.of(key)), "DEL 已存在的 key 必须返回 1");
            assertEquals(0, get.execute(jedis, List.of(key)), "DEL 后 GET 必须为 0");
            jedis.del(key + "-n");
        }
    }

    @Test
    void shortArgsAreRejectedExplicitly() {
        try (Jedis jedis = connect()) {
            RedisCommandHandler set = ServiceProvider.of(RedisCommandHandler.class).getExtension("SET");
            RedisCommandHandler get = ServiceProvider.of(RedisCommandHandler.class).getExtension("GET");
            assertThrows(IllegalArgumentException.class, () -> set.execute(jedis, List.of("only-key")),
                    "SET 参数不足必须显式拒绝");
            assertThrows(IllegalArgumentException.class, () -> get.execute(jedis, List.of()),
                    "GET 参数不足必须显式拒绝");
        }
    }
}
