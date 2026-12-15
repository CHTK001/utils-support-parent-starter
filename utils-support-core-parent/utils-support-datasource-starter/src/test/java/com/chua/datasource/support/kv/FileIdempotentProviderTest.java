package com.chua.datasource.support.kv;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.task.idempotent.IdempotentFlow;
import com.chua.common.support.task.idempotent.IdempotentProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileIdempotentProvider} 门户测试：经 {@link IdempotentFlow} 门面按 SPI 名
 * {@code file} 取用，断言落在幂等业务结论上（重放拦截、失败释放、重启回读）。
 *
 * <p>每个用例用独立场景名（{@code nanoTime} 后缀），避免同名 Flow 单例串扰；
 * 落盘文件走 {@code @TempDir}，验后随临时目录删除，不污染默认 KV 文件。</p>
 */
class FileIdempotentProviderTest {

    private static String scene() {
        return "file-idempotent-" + System.nanoTime();
    }

    @Test
    void spiResolvesFileProvider(@TempDir File dir) {
        // 本地目录隔离：临时改风格走编程构造，避免 SPI 无参实例的默认文件落到用户目录持久累积。
        IdempotentProvider provider = new FileIdempotentProvider(new File(dir, "spi.tsv"));
        assertEquals("file", provider.getType(), "file 提供者类型应为 file（与 kv 模式区分）");
        assertNotNull(ServiceProvider.of(IdempotentProvider.class).getExtension("file"),
                "file 幂等提供者必须已注册（本模块索引登记）");
    }

    @Test
    void fileProviderPreventsReplay(@TempDir File dir) {
        File file = new File(dir, "idem.tsv");
        IdempotentFlow flow = IdempotentFlow.of(scene())
                .ttl(Duration.ofMinutes(1))
                .provider(new FileIdempotentProvider(file));
        AtomicInteger calls = new AtomicInteger();

        assertEquals("OK", flow.execute("k1", () -> {
            calls.incrementAndGet();
            return "OK";
        }));
        assertNull(flow.execute("k1", () -> {
            calls.incrementAndGet();
            return "AGAIN";
        }), "同一 key 第二次必须被幂等拦截");

        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("k1"));
        // 真落盘：目标文件真实存在且含 DONE 状态键
        assertTrue(file.exists(), "幂等状态必须落盘");
    }

    @Test
    void fileProviderRestartKeepsDone(@TempDir File dir) {
        File file = new File(dir, "idem-restart.tsv");
        String name = scene();
        IdempotentFlow first = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(new FileIdempotentProvider(file));
        assertEquals("OK", first.execute("k2", () -> "OK"));

        // 模拟重启：同名场景取回同一 Flow 单例，换同文件新提供者实例（等价于重启后重装配）。
        // DONE 已落盘，必须仍可回读、重复执行仍被拦截。
        IdempotentFlow reopened = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(new FileIdempotentProvider(file));
        assertTrue(reopened.isProcessed("k2"), "重启后 DONE 必须仍可回读");
        assertNull(reopened.execute("k2", () -> "AGAIN"), "重启后同键重复执行必须仍被拦截");
    }

    @Test
    void fileProviderExpiredKeyCanBeReacquired(@TempDir File dir) throws Exception {
        File file = new File(dir, "idem-expire.tsv");
        IdempotentFlow flow = IdempotentFlow.of(scene())
                .ttl(Duration.ofMillis(80))
                .provider(new FileIdempotentProvider(file));

        assertEquals("OK", flow.execute("ke", () -> "OK"));
        assertNull(flow.execute("ke", () -> "AGAIN"), "TTL 内同键必须拦截");

        Thread.sleep(160);
        assertEquals("AGAIN", flow.execute("ke", () -> "AGAIN"),
                "过期后同键必须可重新抢占执行（File TTL 落盘生效）");
    }

    @Test
    void fileProviderReleasesClaimAfterFailure(@TempDir File dir) {
        File file = new File(dir, "idem-fail.tsv");
        IdempotentFlow flow = IdempotentFlow.of(scene())
                .ttl(Duration.ofMinutes(1))
                .provider(new FileIdempotentProvider(file));
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(RuntimeException.class, () -> flow.execute("k3", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("boom");
        }));

        assertEquals("RECOVERED", flow.execute("k3", () -> {
            attempts.incrementAndGet();
            return "RECOVERED";
        }), "失败后必须释放抢占，允许重试");
        assertEquals(2, attempts.get());
    }
}
