package com.chua.common.support.task.idempotent;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link IdempotentFlow} 门户测试：按名称单例、抢占/重放、失败释放后重试、lock 模式。
 *
 * <p>不针对内部 Provider 建单独测试；内存状态是门户公开可替换的依赖，不 mock 产品逻辑本身。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class IdempotentFlowTest {

    @Test
    void sameNameReturnsSingleton() {
        String name = "flow-singleton-" + System.nanoTime();
        IdempotentFlow first = IdempotentFlow.of(name);
        IdempotentFlow second = IdempotentFlow.of(name);
        assertSame(first, second);
        assertEquals(name, first.name());
    }

    @Test
    void duplicateKeyIsRejectedAndMarkedProcessed() {
        String name = "flow-memory-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();

        String first = flow.execute("order-1", () -> {
            calls.incrementAndGet();
            return "OK";
        });
        String second = flow.execute("order-1", () -> {
            calls.incrementAndGet();
            return "DUPLICATE";
        });

        assertEquals("OK", first);
        assertNull(second);
        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("order-1"));
    }

    @Test
    void failureReleasesClaimForRetry() {
        String name = "flow-retry-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger attempts = new AtomicInteger();

        java.lang.RuntimeException failed = assertThrows(java.lang.RuntimeException.class, () ->
                flow.execute("task-1", () -> {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("boom");
                }));
        assertEquals("boom", failed.getCause() == null ? failed.getMessage() : failed.getCause().getMessage());

        String retried = flow.execute("task-1", () -> "RECOVERED-" + attempts.incrementAndGet());
        assertEquals("RECOVERED-2", retried);
        assertEquals(2, attempts.get());
        assertTrue(flow.isProcessed("task-1"));
    }

    @Test
    void lockModeUsesRealLockAndStillPreventsReplay() {
        String name = "flow-lock-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name).lock("object", 500));
        AtomicInteger calls = new AtomicInteger();

        assertEquals("PAID", flow.execute("pay-1", () -> {
            calls.incrementAndGet();
            return "PAID";
        }));
        assertNull(flow.execute("pay-1", () -> {
            calls.incrementAndGet();
            return "AGAIN";
        }));
        assertEquals(1, calls.get());
        assertTrue(flow.isProcessed("pay-1"));
    }

    @Test
    void executeResultRetriesUntilSuccess() {
        String name = "flow-result-retry-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();

        IdempotentResult<String> result = flow.executeResult("order-1",
                new IdempotentOptions(Duration.ofSeconds(5), 3, Duration.ZERO, true, false),
                () -> {
                    int current = calls.incrementAndGet();
                    if (current < 3) {
                        throw new IllegalStateException("boom-" + current);
                    }
                    return "OK-" + current;
                });

        assertTrue(result.succeeded());
        assertEquals("OK-3", result.value());
        assertEquals(3, result.attempts());
        assertEquals(3, calls.get());
        assertTrue(flow.isProcessed("order-1"));
    }

    @Test
    void executeResultReturnsDuplicateWithoutRunningAction() {
        String name = "flow-result-dup-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();

        assertTrue(flow.executeResult("order-1", () -> {
            calls.incrementAndGet();
            return "FIRST";
        }).succeeded());
        IdempotentResult<String> second = flow.executeResult("order-1", () -> {
            calls.incrementAndGet();
            return "SECOND";
        });

        assertTrue(second.duplicate());
        assertNull(second.value());
        assertEquals(1, calls.get());
    }

    @Test
    void executeResultJudgesTimeoutAfterActionCompletes() {
        String name = "flow-result-timeout-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));

        IdempotentResult<String> slow = flow.executeResult("order-1",
                new IdempotentOptions(Duration.ofMillis(30), 1, Duration.ZERO, true, false),
                () -> {
                    sleepQuietly(60);
                    return "SLOW";
                });

        assertTrue(slow.timedOut());
        assertEquals("SLOW", slow.value(), "超时是事后判定，已完成的结果仍可读");
        assertFalse(flow.isProcessed("order-1"), "超时不得标记完成，否则重试会被挡住");

        IdempotentResult<String> retried = flow.executeResult("order-1", () -> "FAST");
        assertTrue(retried.succeeded());
        assertEquals("FAST", retried.value());
    }

    @Test
    void executeResultCapturesErrorOnlyWhenEnabled() {
        String name = "flow-result-error-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));

        AssertionError rethrown = assertThrows(AssertionError.class, () ->
                flow.executeResult("task-1", () -> {
                    throw new AssertionError("fatal");
                }));
        assertEquals("fatal", rethrown.getMessage());
        assertFalse(flow.isProcessed("task-1"), "Error 上抛前必须已释放抢占");

        IdempotentResult<String> captured = flow.executeResult("task-2",
                new IdempotentOptions(null, 1, Duration.ZERO, true, true),
                () -> {
                    throw new AssertionError("captured");
                });
        assertTrue(captured.failed());
        assertInstanceOf(Error.class, captured.error());
        assertEquals("captured", captured.error().getMessage());
    }

    @Test
    void executeBuilderAppliesChainedOptions() {
        String name = "flow-builder-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();

        IdempotentResult<String> result = flow.executeBuilder(() -> {
                    int current = calls.incrementAndGet();
                    if (current < 2) {
                        throw new IllegalStateException("first-fail");
                    }
                    return "OK-" + current;
                })
                .key("order-1")
                .timeoutMillis(2000)
                .attempts(2)
                .retryMillis(1)
                .execute();

        assertTrue(result.succeeded());
        assertEquals("OK-2", result.value());
        assertEquals(2, result.attempts());
        assertTrue(flow.isProcessed("order-1"));
    }

    @Test
    void executeAsyncDeliversCallbacksOnce() {
        String name = "flow-async-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger successHits = new AtomicInteger();
        AtomicInteger completeHits = new AtomicInteger();

        IdempotentResult<String> result = flow.executeAsync("order-1", () -> "OK")
                .onSuccess(value -> successHits.incrementAndGet())
                .onComplete(ignored -> completeHits.incrementAndGet())
                .await();

        assertTrue(result.succeeded());
        assertEquals("OK", result.value());
        assertEquals(1, successHits.get());
        assertEquals(1, completeHits.get());
        assertTrue(flow.isProcessed("order-1"));
    }

    @Test
    void executeAsyncDuplicateSkipsAction() {
        String name = "flow-async-dup-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        assertTrue(flow.executeAsync("order-1", () -> "FIRST").await().succeeded());
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger duplicateHits = new AtomicInteger();

        IdempotentResult<String> second = flow.executeAsync("order-1", () -> {
                    calls.incrementAndGet();
                    return "SECOND";
                })
                .onDuplicate(duplicateHits::incrementAndGet)
                .await();

        assertTrue(second.duplicate());
        assertEquals(0, calls.get());
        assertEquals(1, duplicateHits.get());
    }

    @Test
    void executeAsyncRetriesThenReportsFailure() {
        String name = "flow-async-fail-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger failureHits = new AtomicInteger();

        IdempotentResult<String> result = flow.<String>executeAsync("order-1",
                        new IdempotentOptions(Duration.ofSeconds(5), 2, Duration.ZERO, true, false),
                        () -> {
                            calls.incrementAndGet();
                            throw new IllegalStateException("boom");
                        })
                .onFailure(ignored -> failureHits.incrementAndGet())
                .await();

        assertTrue(result.failed());
        assertEquals(2, result.attempts());
        assertEquals(2, calls.get());
        assertEquals(1, failureHits.get());
        assertFalse(flow.isProcessed("order-1"));
    }

    @Test
    void executeAsyncMonoReplayRunsActionOnce() {
        String name = "flow-async-mono-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger calls = new AtomicInteger();

        IdempotentTask<String> task = flow.executeAsync("order-1", () -> {
            calls.incrementAndGet();
            return "OK";
        });

        assertEquals("OK", task.mono().block().value());
        assertEquals("OK", task.mono().block().value());
        assertEquals(1, calls.get());
    }

    @Test
    void executeAsyncReportsTimeoutAfterActionCompletes() {
        String name = "flow-async-timeout-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicInteger timeoutHits = new AtomicInteger();

        IdempotentResult<String> result = flow.executeAsync("order-1",
                        new IdempotentOptions(Duration.ofMillis(30), 1, Duration.ZERO, true, false),
                        () -> {
                            sleepQuietly(60);
                            return "SLOW";
                        })
                .onTimeout(ignored -> timeoutHits.incrementAndGet())
                .await();

        assertTrue(result.timedOut());
        assertEquals("SLOW", result.value());
        assertEquals(1, timeoutHits.get());
        assertFalse(flow.isProcessed("order-1"));
    }

    @Test
    void supersededWhenClaimExpiresWhileActionRuns() throws Exception {
        String name = "flow-fence-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMillis(50))
                .provider(DefaultIdempotentProvider.of(name));
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<IdempotentResult<String>> slowResult = new AtomicReference<>();

        Thread slow = new Thread(() -> slowResult.set(flow.executeResult("order-1", () -> {
            started.countDown();
            sleepQuietly(200);
            return "SLOW";
        })));
        slow.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));

        // 抢占已过期，第二个请求可以接手并标记完成
        sleepQuietly(120);
        IdempotentResult<String> stolen = flow.executeResult("order-1", () -> "FAST");
        assertTrue(stolen.succeeded());
        assertEquals("FAST", stolen.value());

        slow.join(3000);
        assertNotNull(slowResult.get());
        assertTrue(slowResult.get().superseded(), "过期抢占不得覆盖成已完成");
        assertEquals("SLOW", slowResult.get().value(), "动作已完成，结果仍可读");
    }

    @Test
    void cancelInterruptsRunningActionAndKeepsKeyOpen() {
        String name = "flow-cancel-" + System.nanoTime();
        IdempotentFlow flow = IdempotentFlow.of(name)
                .ttl(Duration.ofMinutes(1))
                .provider(DefaultIdempotentProvider.of(name));
        AtomicBoolean interrupted = new AtomicBoolean();

        IdempotentTask<String> task = flow.executeAsync("order-1", () -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException error) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", error);
            }
            return "DONE";
        });

        sleepQuietly(150);
        assertTrue(task.cancel());
        assertNull(task.awaitQuietly());
        sleepQuietly(200);
        assertTrue(interrupted.get(), "取消必须真打断阻塞中的动作");
        assertFalse(flow.isProcessed("order-1"), "被取消的执行不得标记完成");
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(error);
        }
    }
}
