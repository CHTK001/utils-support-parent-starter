package com.chua.common.support.ai.mcp;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link StdioMcpClient} 的门户测试：只经公共入口（{@code init/listTools/callTool/isInitialized/close}）
 * 观测行为；替身是独立进程 {@code FakeMcpServer}（src/test/resources/mcp 的源码在首次用例前
 * 用 JDK 编译器编到临时目录，之后以 {@code java -cp <dir> FakeMcpServer} 启动，避免每个用例
 * 重复走源码模式编译而拖慢/超时），经真实 stdio JSON-RPC 协议应答，不 mock 本客户端逻辑。</p>
 *
 * <p>{@code java}/{@code javac} 不可用时整类按用例跳过（计 skipped），不把环境缺失伪装成通过。</p>
 *
 * @author CH
 */
class StdioMcpClientTest {

    /**
     * 编译后的假服务端目录（整个类共享，首次用例编译一次）。
     */
    private static Path serverClasses;

    /**
     * 编译失败原因（非空时所有用例跳过）。
     */
    private static String compileFailure;

    /**
     * 当前客户端（每例一个，结束后关闭）。
     */
    private StdioMcpClient client;

    /**
     * 临时目录（进程工作目录）。
     */
    @TempDir
    private Path tempDir;

    /**
     * 定位并编译假服务端（只编译一次），确认 {@code java}/{@code javac} 可用。
     *
     * @throws IOException 脚本定位或编译目录创建失败
     */
    @BeforeEach
    void locateFakeServer() throws IOException {
        URL resource = getClass().getClassLoader().getResource("mcp/FakeMcpServer.java");
        Assumptions.assumeTrue(resource != null, "FakeMcpServer.java 不在测试类路径上");
        if (serverClasses == null && compileFailure == null) {
            compileServer(Path.of(java.net.URI.create(resource.toString())));
        }
        Assumptions.assumeTrue(compileFailure == null, compileFailure);
        String javaExe = javaExecutable();
        Assumptions.assumeTrue(javaExe != null, "PATH 上无 java，跳过 stdio 客户端探针");
    }

    /**
     * 用 JDK 编译器把假服务端源码编到临时目录（幂等，只做一次）。
     *
     * @param source 假服务端源码
     */
    private static synchronized void compileServer(Path source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            compileFailure = "当前 JRE 无 javac，跳过 stdio 客户端探针";
            return;
        }
        Path out = null;
        try {
            out = Files.createTempDirectory("fake-mcp-server-");
            try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
                boolean ok = compiler.getTask(null, files, null, List.of("-d", out.toString()), null,
                        files.getJavaFileObjects(source.toFile())).call();
                if (!ok) {
                    compileFailure = "FakeMcpServer 编译失败，跳过 stdio 客户端探针";
                    return;
                }
            }
            serverClasses = out;
        } catch (IOException failure) {
            compileFailure = "FakeMcpServer 编译目录创建失败: " + failure.getMessage();
        }
    }

    /**
     * 删除编译产物目录（尽力而为）。
     */
    @org.junit.jupiter.api.AfterAll
    static void deleteServerClasses() {
        if (serverClasses != null) {
            try (java.util.stream.Stream<Path> walk = Files.walk(serverClasses)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 进程仍持有句柄时留给系统临时目录清理
                    }
                });
            } catch (IOException ignored) {
                // 同上
            }
            serverClasses = null;
        }
    }

    /**
     * 关闭当前客户端，并主动清理临时目录。
     *
     * <p>Windows 上子进程（{@code java FakeMcpServer.java}，工作目录=tempDir）退出后，
     * 目录句柄可能延迟释放；若留给 JUnit 的 {@code @TempDir} 清理，会偶发
     * 「另一个程序正在使用此文件」。这里先按重试删除，删干净后 JUnit 清理即无事可做。</p>
     */
    @AfterEach
    void closeClient() throws InterruptedException {
        if (client != null) {
            client.close();
            client = null;
        }
        for (int attempt = 0; attempt < 20 && Files.exists(tempDir); attempt++) {
            deleteQuietly(tempDir);
            if (Files.exists(tempDir)) {
                Thread.sleep(50L);
            }
        }
    }

    /**
     * 递归删除目录（尽力而为，不抛异常）。
     *
     * @param dir 目录
     */
    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 句柄未释放时留给下一轮重试
                }
            });
        } catch (IOException ignored) {
            // 下一轮重试
        }
    }

    /**
     * 握手：init 后已初始化，close 后回落且重复 close 不抛异常。
     */
    @Test
    void handshakeAndClose() {
        client = newClient();
        assertFalse(client.isInitialized(), "未 init 时不应已初始化");
        client.init();
        assertTrue(client.isInitialized(), "init 后应已初始化");
        client.init();
        assertTrue(client.isInitialized(), "重复 init 应幂等");
        client.close();
        assertFalse(client.isInitialized(), "close 后应回落为未初始化");
        client.close();
        assertFalse(client.isInitialized(), "重复 close 应安全");
    }

    /**
     * 工具列表：经 tools/list 握手拉取到 run/run_batch/session 三件套，
     * 且 schema 结构透传（必填 cmd、枚举 action）。
     */
    @Test
    void listToolsReturnsServerCatalog() {
        client = newClient();
        List<McpToolDescriptor> tools = client.listTools();
        assertTrue(client.isInitialized(), "listTools 应惰性初始化");
        assertEquals(3, tools.size(), "应拉到 3 个工具");
        Map<String, McpToolDescriptor> byName = tools.stream()
                .collect(Collectors.toMap(McpToolDescriptor::getName, tool -> tool));
        assertEquals(Set.of("run", "run_batch", "session"), byName.keySet());
        assertEquals("fake-mcp", byName.get("run").getServerName());
        @SuppressWarnings("unchecked")
        List<Object> required = (List<Object>) byName.get("run").getInputSchema().get("required");
        assertEquals(List.of("cmd"), required);
        assertNotNull(byName.get("session").getInputSchema().get("properties"));
    }

    /**
     * 调用成功：tool 成功（isError=false）回文本；isError=true 回错误结果；
     * 未知工具走 JSON-RPC 错误回错误结果；缺工具名直接拦截。
     */
    @Test
    void callToolSuccessAndErrors() {
        client = newClient();
        McpToolResult ok = client.callTool(new McpToolCall("run", Map.of("cmd", "echo hi")));
        assertTrue(ok.isSuccess(), "run 应成功: " + ok.getErrorMessage());
        assertEquals("echo:echo hi", ok.getContent());

        McpToolResult boom = client.callTool(new McpToolCall("run", Map.of("cmd", "boom now")));
        assertFalse(boom.isSuccess(), "isError=true 应映射为失败结果");
        assertEquals("fake boom failure", boom.getErrorMessage());

        McpToolResult unknown = client.callTool(new McpToolCall("nope", Map.of()));
        assertFalse(unknown.isSuccess(), "未知工具应映射为失败结果");
        assertTrue(String.valueOf(unknown.getErrorMessage()).contains("unknown tool"),
                "应透传服务端错误文案: " + unknown.getErrorMessage());

        McpToolResult blank = client.callTool(new McpToolCall(" ", Map.of()));
        assertFalse(blank.isSuccess(), "空白工具名应被拦截");
    }

    /**
     * 服务端死亡后客户端标记回落，下一次调用惰性重启进程并恢复可用。
     */
    @Test
    void serverDeathRecoversOnNextCall() throws Exception {
        client = newClient();
        McpToolResult dying = client.callTool(new McpToolCall("die", Map.of()));
        assertTrue(dying.isSuccess(), "die 工具应先回结果再退出: " + dying.getErrorMessage());
        assertEquals("dying", dying.getContent());
        // 读线程观察到 EOF 后标记回落；给足时间窗轮询而不是固定睡。
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (client.isInitialized() && System.nanoTime() < deadline) {
            Thread.sleep(50L);
        }
        assertFalse(client.isInitialized(), "服务端退出后应回落为未初始化");

        McpToolResult recovered = client.callTool(new McpToolCall("run", Map.of("cmd", "after restart")));
        assertTrue(recovered.isSuccess(), "重启后应恢复可用: " + recovered.getErrorMessage());
        assertEquals("echo:after restart", recovered.getContent());
        assertTrue(client.isInitialized(), "重启后应已初始化");
    }

    /**
     * 请求超时摘除在途等待：慢响应（3s）在 800ms 超时下回错误，
     * 迟到的响应不串扰后续快速调用，且客户端仍可用。
     */
    @Test
    void requestTimeoutDropsLateResponse() {
        client = StdioMcpClient.builder(fakeCommand())
                .serverName("fake-mcp")
                .workingDirectory(tempDir)
                .requestTimeout(Duration.ofMillis(800))
                .build();
        McpToolResult slow = client.callTool(new McpToolCall("run", Map.of("cmd", "slow please")));
        assertFalse(slow.isSuccess(), "慢请求应超时失败");
        assertTrue(String.valueOf(slow.getErrorMessage()).contains("超时"),
                "错误应说明超时: " + slow.getErrorMessage());
        McpToolResult fast = client.callTool(new McpToolCall("run", Map.of("cmd", "fast again")));
        assertTrue(fast.isSuccess(), "超时后应仍可用: " + fast.getErrorMessage());
        assertEquals("echo:fast again", fast.getContent());
    }

    /**
     * 并发调用：多路在途请求按 id 各自收口，不串结果。
     */
    @Test
    void concurrentCallsDoNotCrossWire() throws Exception {
        client = newClient();
        int callers = 8;
        ExecutorService pool = new java.util.concurrent.ThreadPoolExecutor(
                callers, callers, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.LinkedBlockingQueue<>());
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int index = 0; index < callers; index++) {
                String cmd = "cmd-" + index;
                Callable<String> task = () -> {
                    McpToolResult result = client.callTool(new McpToolCall("run", Map.of("cmd", cmd)));
                    assertTrue(result.isSuccess(), "并发调用应成功: " + result.getErrorMessage());
                    return String.valueOf(result.getContent());
                };
                futures.add(pool.submit(task));
            }
            for (int index = 0; index < callers; index++) {
                assertEquals("echo:cmd-" + index, futures.get(index).get(30, java.util.concurrent.TimeUnit.SECONDS),
                        "第 " + index + " 路并发结果不应串扰");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 命令为空时构建期拒绝（无进程可拉起）。
     */
    @Test
    void emptyCommandRejected() {
        assertThrows(IllegalArgumentException.class, () -> StdioMcpClient.builder(List.of()));
        assertThrows(IllegalArgumentException.class, () -> StdioMcpClient.builder());
        assertThrows(IllegalArgumentException.class, () -> StdioMcpClient.of());
    }

    /**
     * 按缺省参数创建客户端。
     *
     * @return 客户端
     */
    private StdioMcpClient newClient() {
        return StdioMcpClient.builder(fakeCommand())
                .serverName("fake-mcp")
                .workingDirectory(tempDir)
                .startupTimeout(Duration.ofSeconds(30))
                .requestTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * 假服务端启动命令：{@code java -cp <编译目录> FakeMcpServer}。
     *
     * @return 命令列表
     */
    private List<String> fakeCommand() {
        return List.of(javaExecutable(), "-cp", serverClasses.toString(), "FakeMcpServer");
    }

    /**
     * 解析 PATH 上的 java 可执行文件。
     *
     * @return java 路径，找不到返回 {@code null}
     */
    private static String javaExecutable() {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return null;
        }
        String exe = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? "java.exe" : "java";
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir == null || dir.isBlank()) {
                continue;
            }
            Path candidate = Path.of(dir, exe);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        // 兜底：当前 JVM 的 java 可执行文件（测试期必存在）。
        String home = System.getProperty("java.home");
        if (home != null) {
            Path candidate = Path.of(home, "bin", exe);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return null;
    }
}
