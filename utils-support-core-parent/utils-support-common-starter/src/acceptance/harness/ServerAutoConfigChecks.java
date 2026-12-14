package com.chua.common.support.network.server;

import com.chua.common.support.network.server.ServerSetting;

/** Checks configuration precedence and repeatability without opening any network listener. */
public final class ServerAutoConfigChecks {
    private static int checks;
    private static int failures;

    private static void check(String name, boolean result) {
        checks++;
        if (!result) { failures++; }
        System.out.println((result ? "PASS " : "FAIL ") + name);
    }

    public static void main(String[] args) {
        ServerSetting setters = new ServerSetting();
        setters.setWorkerThreads(3);
        setters.setBacklog(37);
        setters.setMaxFrameSize(12345);
        setters.setMaxKeepAliveRequests(19);
        setters.setReactor(Runtime.getRuntime().availableProcessors() < 8);
        setters.setMaxConnections(321);
        setters.setMaxConcurrency(0);
        setters.setBufferSize(3073);
        setters.setUseDirectBuffer(true);
        setters.setBossThreads(2);
        setters.setAcceptBatch(17);
        setters.setMaxReadBufferSize(65537);
        setters.setMaxPendingWriteBytes(1234567L);
        setters.setSoSndBuf(65536);
        setters.setSoRcvBuf(131072);
        setters.setMaxRequestSize(2097152L);
        setters.autoConfig().autoConfig();
        check("setter worker threads retained", setters.getWorkerThreads() == 3);
        check("setter backlog retained", setters.getBacklog() == 37);
        check("setter frame limit retained", setters.getMaxFrameSize() == 12345);
        check("setter keep-alive retained", setters.getMaxKeepAliveRequests() == 19);
        check("setter reactor retained", setters.isReactor() == (Runtime.getRuntime().availableProcessors() < 8));
        check("setter connection limit retained", setters.getMaxConnections() == 321);
        check("setter unlimited concurrency retained", setters.getMaxConcurrency() == 0);
        check("setter buffer retained", setters.getBufferSize() == 3073);
        check("setter direct memory retained", setters.isUseDirectBuffer());
        check("setter boss threads retained", setters.getBossThreads() == 2);
        check("setter accept batch retained", setters.getAcceptBatch() == 17);
        check("setter max read buffer retained", setters.getMaxReadBufferSize() == 65537);
        check("setter pending write retained", setters.getMaxPendingWriteBytes() == 1234567L);
        check("setter sndbuf retained", setters.getSoSndBuf() == 65536);
        check("setter rcvbuf retained", setters.getSoRcvBuf() == 131072);
        check("setter request size retained", setters.getMaxRequestSize() == 2097152L);

        ServerSetting built = ServerSetting.builder().workerThreads(3).backlog(37).maxFrameSize(12345)
                .maxKeepAliveRequests(19).reactor(Runtime.getRuntime().availableProcessors() < 8)
                .maxConnections(321).maxConcurrency(0).bufferSize(3073).useDirectBuffer(true)
                .bossThreads(2).acceptBatch(17).maxReadBufferSize(65537)
                .maxPendingWriteBytes(1234567L).soSndBuf(65536).soRcvBuf(131072).maxRequestSize(2097152L).build();
        built.autoConfig().autoConfig();
        check("builder worker threads retained", built.getWorkerThreads() == 3);
        check("builder backlog retained", built.getBacklog() == 37);
        check("builder frame limit retained", built.getMaxFrameSize() == 12345);
        check("builder keep-alive retained", built.getMaxKeepAliveRequests() == 19);
        check("builder reactor retained", built.isReactor() == (Runtime.getRuntime().availableProcessors() < 8));
        check("builder connection limit retained", built.getMaxConnections() == 321);
        check("builder unlimited concurrency retained", built.getMaxConcurrency() == 0);
        check("builder buffer retained", built.getBufferSize() == 3073);
        check("builder direct memory retained", built.isUseDirectBuffer());
        check("builder boss threads retained", built.getBossThreads() == 2);
        check("builder accept batch retained", built.getAcceptBatch() == 17);
        check("builder max read buffer retained", built.getMaxReadBufferSize() == 65537);
        check("builder pending write retained", built.getMaxPendingWriteBytes() == 1234567L);
        check("builder sndbuf retained", built.getSoSndBuf() == 65536);
        check("builder rcvbuf retained", built.getSoRcvBuf() == 131072);
        check("builder request size retained", built.getMaxRequestSize() == 2097152L);
        ServerSetting auto = ServerSetting.auto();
        int connections = auto.getMaxConnections();
        int buffer = auto.getBufferSize();
        int autoBoss = auto.getBossThreads();
        int autoBatch = auto.getAcceptBatch();
        int autoReadCap = auto.getMaxReadBufferSize();
        long autoPending = auto.getMaxPendingWriteBytes();
        long autoRequest = auto.getMaxRequestSize();
        auto.autoConfig();
        check("repeated auto configuration is stable", connections == auto.getMaxConnections() && buffer == auto.getBufferSize()
                && autoBoss == auto.getBossThreads() && autoBatch == auto.getAcceptBatch()
                && autoReadCap == auto.getMaxReadBufferSize() && autoPending == auto.getMaxPendingWriteBytes()
                && autoRequest == auto.getMaxRequestSize());
        check("automatic boss threads bounded", auto.getBossThreads() >= 1 && auto.getBossThreads() <= 4);
        check("automatic accept batch bounded", auto.getAcceptBatch() >= 1 && auto.getAcceptBatch() <= 4096);
        check("automatic read buffer cap bounded", auto.getMaxReadBufferSize() >= auto.getBufferSize()
                && auto.getMaxReadBufferSize() <= 1024 * 1024);
        check("automatic pending write bounded", auto.getMaxPendingWriteBytes() >= 256L * 1024L
                && auto.getMaxPendingWriteBytes() <= 8L * 1024 * 1024);
        check("automatic request size bounded", auto.getMaxRequestSize() >= 1024L * 1024L
                && auto.getMaxRequestSize() <= 64L * 1024 * 1024);
        long budgetKb = Runtime.getRuntime().maxMemory() * 3L / 5L / 1024L;
        check("automatic connection estimate respects heap budget", auto.getMaxConnections() > 0
                && auto.getMaxConnections() * auto.effectivePerConnectionKb() <= budgetKb);
        ServerMetrics metrics = new ServerMetrics();
        check("metrics empty rates", metrics.getAverageQps() == 0 && metrics.getErrorRate() == 0
                && metrics.getSuccessRate() == 1.0d && metrics.getConnectionRejectRate() == 0);
        for (int i = 0; i < 100; i++) {
            metrics.incrementRequests();
            metrics.recordLatency(2_000_000L);
        }
        for (int i = 0; i < 5; i++) {
            metrics.incrementErrors();
        }
        check("metrics derived rates", Math.abs(metrics.getErrorRate() - 0.05d) < 1e-9
                && Math.abs(metrics.getSuccessRate() - 0.95d) < 1e-9);
        check("metrics average qps positive", metrics.getAverageQps() > 0);
        check("metrics average rps equals qps", metrics.getAverageRps() == metrics.getAverageQps()
                && metrics.getAverageRps() > 0);
        check("metrics latency quantile clamps", metrics.getLatencyQuantileMillis(0.5d) == 5
                && metrics.getLatencyQuantileMillis(2.0d) == 5 && metrics.getLatencyQuantileMillis(-1.0d) == 5);
        ServerSetting event = new ServerSetting();
        event.autoConfig();
        event.setIoThreads(1);
        event.autoConfig();
        check("explicit IO threads replace previously automatic loops", event.getIoThreads() == 1 && event.getEventLoops() == 1);
        check("fractional KB buffer rounds upward", setters.effectivePerConnectionKb() == 16);
        check("fd parser reads soft column", ServerSetting.parseFdLimit("Max open files            1024                 1048576              files") == 1024);
        check("fd parser accepts whitespace", ServerSetting.parseFdLimit("  Max open files\t4096\t65536\tfiles ") == 4096);
        check("fd parser preserves unlimited", ServerSetting.parseFdLimit("Max open files            unlimited            unlimited            files") == Long.MAX_VALUE);
        check("fd parser preserves zero", ServerSetting.parseFdLimit("Max open files 0 65536 files") == 0);
        check("fd parser rejects unrelated resource", ServerSetting.parseFdLimit("Max processes 1024 2048 processes") == -1);
        check("fd parser rejects malformed number", ServerSetting.parseFdLimit("Max open files invalid 65536 files") == -1);
        check("fd parser rejects overflow", ServerSetting.parseFdLimit("Max open files 999999999999999999999999 65536 files") == -1);
        check("fd parser accepts absent input", ServerSetting.parseFdLimit(null) == -1);
        ServerSetting.ServerSettingBuilder reuse = ServerSetting.builder().workerThreads(5).bufferSize(4097);
        ServerSetting a = reuse.build().autoConfig();
        ServerSetting b = reuse.build().autoConfig();
        check("reused builder preserves explicit values", a != b && a.getWorkerThreads() == 5
                && b.getWorkerThreads() == 5 && a.getBufferSize() == 4097 && b.getBufferSize() == 4097);
        check("last IO alias setter wins in builder", ServerSetting.builder().eventLoops(3).ioThreads(1)
                .build().autoConfig().getEventLoops() == 1);
        check("last event alias setter wins in builder", ServerSetting.builder().ioThreads(3).eventLoops(1)
                .build().autoConfig().getIoThreads() == 1);
        event.setEventLoops(0);
        event.autoConfig();
        check("zero restores automatic IO selection", event.getEventLoops() == event.resolveEventLoops(
                Runtime.getRuntime().availableProcessors(), System.getProperty("os.name").startsWith("Windows")));
        // worker/boss 解析：显式值原样生效，不被 cpus*4 抬高；未显式时走自动公式
        check("explicit worker not inflated by resolver",
                ServerSetting.builder().workerThreads(3).build().resolveWorkerThreads() == 3);
        check("setter explicit worker not inflated by resolver", setters.resolveWorkerThreads() == 3);
        ServerSetting noWorker = ServerSetting.builder().build();
        check("implicit worker uses auto formula",
                noWorker.resolveWorkerThreads() == Math.max(noWorker.getWorkerThreads(),
                        Runtime.getRuntime().availableProcessors() * 4));
        check("explicit boss resolves as-is",
                ServerSetting.builder().bossThreads(2).build().resolveBossThreads() == 2);
        check("boss floor is one",
                ServerSetting.builder().bossThreads(0).build().resolveBossThreads() == 1);
        check("windows event loops capped at four",
                new ServerSetting().resolveEventLoops(Runtime.getRuntime().availableProcessors(), true) <= 4);
        check("netty-style worker uses unified event loops",
                ServerSetting.builder().eventLoops(2).build().resolveEventLoops() == 2);
        System.out.println("RESULT autoChecks=" + checks + " fail=" + failures);
        if (failures != 0) { throw new AssertionError("configuration failures=" + failures); }
    }
}
