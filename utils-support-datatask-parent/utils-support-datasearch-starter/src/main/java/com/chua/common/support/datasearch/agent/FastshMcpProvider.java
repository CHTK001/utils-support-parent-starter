package com.chua.common.support.datasearch.agent;

import com.chua.common.support.ai.mcp.McpClient;
import com.chua.common.support.ai.mcp.McpToolCall;
import com.chua.common.support.ai.mcp.McpToolDescriptor;
import com.chua.common.support.ai.mcp.McpToolResult;
import com.chua.common.support.ai.mcp.StdioMcpClient;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.utils.StringUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * fastsh MCP 提供者：把本机 {@code fastsh.exe mcp}（Rust 常驻进程，见
 * https://github.com/QwinkleTee/fastsh）以 stdio 传输接入本仓 MCP 契约体系。
 *
 * <p>fastsh 不是 npm 包、也没有 Node 运行时，它的 MCP 入口是原生可执行文件加
 * {@code mcp} 子命令，因此本类不走 {@code npx} 安装路径，而是：</p>
 * <ul>
 *   <li>{@link #create()} 返回真正拉起子进程并走 JSON-RPC 的 {@link StdioMcpClient}
 *       （基类缺省的占位客户端到此被覆写）；</li>
 *   <li>{@code install/uninstall} 仍复用基类的编辑器配置写入，只是命令与参数
 *       换成 {@code <fastsh.exe> mcp [--root <目录>]}。</li>
 * </ul>
 *
 * <h2>可执行文件与根目录解析</h2>
 * <ul>
 *   <li>可执行文件：系统属性 {@code fastsh.exe} &gt; 环境变量 {@code FASTSH_EXE}
 *       &gt; {@code %LOCALAPPDATA%\fastsh\fastsh.exe} &gt; PATH 上的 {@code fastsh}；</li>
 *   <li>根目录（{@code --root}，把内置文件操作与 cwd 围栏在目录内）：
 *       系统属性 {@code fastsh.root} &gt; 环境变量 {@code FASTSH_ROOT}，均未设置
 *       时不带 {@code --root}；</li>
 *   <li>握手与单请求超时可由系统属性 {@code fastsh.startup-timeout-ms} /
 *       {@code fastsh.request-timeout-ms}（毫秒）覆盖。</li>
 * </ul>
 *
 * <h2>工具集</h2>
 * <ul>
 *   <li>{@code run}：单条 POSIX 命令（进程内内置命令零子进程）；</li>
 *   <li>{@code run_batch}：多命令并行/DAG 批跑；</li>
 *   <li>{@code session}：常驻后台进程/REPL 会话管理（start/read/write/kill/list）。</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.52
 */
@Slf4j
@Spi("fastsh")
public class FastshMcpProvider extends AbstractExternalMcpInstallerProvider {

    /**
     * 服务名（SPI 名与编辑器配置键同名）。
     */
    public static final String NAME = "fastsh";

    /**
     * 可执行文件系统属性键。
     */
    public static final String EXE_PROPERTY = "fastsh.exe";

    /**
     * 可执行文件环境变量键。
     */
    public static final String EXE_ENV = "FASTSH_EXE";

    /**
     * 根目录系统属性键。
     */
    public static final String ROOT_PROPERTY = "fastsh.root";

    /**
     * 根目录环境变量键（与 fastsh 自身的围栏变量同名）。
     */
    public static final String ROOT_ENV = "FASTSH_ROOT";

    /**
     * 握手超时系统属性键（毫秒）。
     */
    public static final String STARTUP_TIMEOUT_PROPERTY = "fastsh.startup-timeout-ms";

    /**
     * 单请求超时系统属性键（毫秒）。
     */
    public static final String REQUEST_TIMEOUT_PROPERTY = "fastsh.request-timeout-ms";

    /**
     * 超时下限（毫秒）：小于该值视为未配置，避免误填 0 把握手拖死。
     */
    private static final long MIN_TIMEOUT_MS = 1000L;

    @Override
    public String name() {
        return NAME;
    }

    /**
     * fastsh 不是 npm 包，本方法仅为满足基类契约（基类的安装路径已被
     * {@link #mcpCommand()} 覆写，不会触达这里）。
     *
     * @return 空串
     */
    @Override
    protected String npmPackage() {
        return "";
    }

    /**
     * 编辑器配置里写入的服务名键。
     *
     * @return {@code fastsh}
     */
    @Override
    protected String mcpServerKey() {
        return NAME;
    }

    /**
     * 编辑器配置里写入的启动命令（解析后的 fastsh 可执行文件绝对或相对路径）。
     *
     * @return fastsh 可执行文件
     */
    @Override
    protected String mcpCommand() {
        return resolveExecutable();
    }

    /**
     * 编辑器配置里写入的启动参数：{@code mcp}，配置了根目录时再加 {@code --root <目录>}。
     *
     * @return 启动参数列表
     */
    @Override
    protected List<String> mcpArgs() {
        return commandArguments(resolveRoot());
    }

    /**
     * 创建真正走 stdio 的客户端（覆写基类占位客户端）。
     *
     * @return 已配置好命令与根目录的 stdio 客户端
     */
    @Override
    public McpClient create() {
        return StdioMcpClient.builder(command())
                .serverName(NAME)
                .startupTimeout(Duration.ofMillis(resolveTimeoutMs(STARTUP_TIMEOUT_PROPERTY, 30_000L)))
                .requestTimeout(Duration.ofMillis(resolveTimeoutMs(REQUEST_TIMEOUT_PROPERTY, 120_000L)))
                .build();
    }

    /**
     * 在基类占位处理之上改为真实调用：委托给 stdio 客户端的工具调用。
     *
     * <p>与其它外部提供者不同，本类在 {@link #create()} 里返回的客户端本身已可真实
     * 执行，故这里只保留给直接构造本提供者并调用 {@link #create()} 的调用方；
     * 经 SPI 注册表取到本实例后应走 {@code create().callTool(...)}，不要再绕回
     * {@code handleExternalTool} 的占位文案。</p>
     *
     * @param toolCall 工具调用
     * @return 不应到达的占位错误（真实路径见 {@link #create()}）
     */
    @Override
    protected McpToolResult handleExternalTool(McpToolCall toolCall) {
        return McpToolResult.error("工具[" + toolCall.getToolName()
                + "] 请通过 create() 取 StdioMcpClient 后调用");
    }

    /**
     * fastsh 三个工具的描述符（与服务端 tools/list 返回保持一致；参数 schema
     * 在真实调用前以服务端下发为准，本列表只承担目录展示与离线占位）。
     *
     * @return 工具描述符列表
     */
    @Override
    protected List<McpToolDescriptor> browserToolDescriptors() {
        return toolDescriptors();
    }

    /**
     * fastsh 工具描述符（run / run_batch / session）。
     *
     * @return 工具描述符列表
     */
    public static List<McpToolDescriptor> toolDescriptors() {
        return List.of(
                new McpToolDescriptor("run",
                        "Run a single POSIX/bash command in-process (rg, grep, fd, find, ls, cat, "
                                + "head, tail, wc, sort, uniq, sed, diff, cut, tr, awk, jq, xargs, tee, "
                                + "nl, stat, du, outline, slice, fetch, websearch, mkdir, rm, cp, mv, "
                                + "fold, compact) or isolated Windows external .exe with zero "
                                + "orphan-pipe hangs.",
                        Map.of("type", "object", "properties", Map.of(
                                "cmd", Map.of("type", "string",
                                        "description", "POSIX/bash command string"),
                                "cwd", Map.of("type", "string",
                                        "description", "Optional working directory"),
                                "timeout_ms", Map.of("type", "integer",
                                        "description", "Optional timeout in milliseconds"),
                                "compact", Map.of("type", "boolean",
                                        "description", "Fold repetitive build/test chatter"),
                                "max_output_bytes", Map.of("type", "integer",
                                        "description", "Max response bytes (0 disables)")),
                                "required", List.of("cmd"))),
                new McpToolDescriptor("run_batch",
                        "Run N commands in parallel (or DAG after order) using shorthand cmds "
                                + "+ top-level cwd or jobs objects, enforcing a compact total "
                                + "response budget.",
                        Map.of("type", "object", "properties", Map.of(
                                "cmds", Map.of("type", "array",
                                        "items", Map.of("type", "string"),
                                        "description", "Shorthand command strings sharing top-level cwd"),
                                "jobs", Map.of("type", "array",
                                        "description", "Detailed job objects with per-job cwd and DAG id/after"),
                                "cwd", Map.of("type", "string",
                                        "description", "Default working directory for all jobs"),
                                "timeout_ms", Map.of("type", "integer",
                                        "description", "Default per-job timeout in milliseconds"),
                                "max_concurrency", Map.of("type", "integer",
                                        "description", "Maximum concurrent jobs"),
                                "max_output_bytes", Map.of("type", "integer",
                                        "description", "Total batch response byte cap"),
                                "compact", Map.of("type", "boolean",
                                        "description", "Fold repetitive build/test chatter"),
                                "fail_fast", Map.of("type", "boolean",
                                        "description", "Cancel unstarted jobs on first failure")))),
                new McpToolDescriptor("session",
                        "Manage long-running background processes or REPL sessions "
                                + "(start, read, write, kill, list) with optional wait_for regex "
                                + "or port:<N> readiness check.",
                        Map.of("type", "object", "properties", Map.of(
                                "action", Map.of("type", "string",
                                        "enum", List.of("start", "read", "write", "kill", "list"),
                                        "description", "Session action"),
                                "id", Map.of("type", "string",
                                        "description", "Session ID returned by start"),
                                "cmd", Map.of("type", "string",
                                        "description", "Command to launch (required for start)"),
                                "cwd", Map.of("type", "string",
                                        "description", "Optional working directory for start"),
                                "input", Map.of("type", "string",
                                        "description", "Text to send to stdin (required for write)"),
                                "wait_ms", Map.of("type", "integer",
                                        "description", "Wait time in milliseconds when buffer is empty"),
                                "wait_for", Map.of("type", "string",
                                        "description", "Regex or port:<N> to wait for"),
                                "timeout_ms", Map.of("type", "integer",
                                        "description", "Max milliseconds to wait for wait_for")),
                                "required", List.of("action"))));
    }

    /**
     * 解析生效的启动命令（可执行文件 + {@code mcp} + 可选 {@code --root}）。
     *
     * @return 启动命令列表
     */
    public static List<String> command() {
        List<String> command = new ArrayList<>(4);
        command.add(resolveExecutable());
        command.addAll(commandArguments(resolveRoot()));
        return command;
    }

    /**
     * 拼 {@code mcp} 之后的参数：子命令固定为 {@code mcp}，根目录非空时追加围栏。
     *
     * @param root 根目录，可为 {@code null}
     * @return 参数列表
     */
    public static List<String> commandArguments(String root) {
        if (StringUtils.isBlank(root)) {
            return List.of("mcp");
        }
        return List.of("mcp", "--root", root.trim());
    }

    /**
     * 解析 fastsh 可执行文件：系统属性 &gt; 环境变量 &gt;
     * {@code %LOCALAPPDATA%\fastsh\fastsh.exe}（存在时）&gt; PATH 上的 {@code fastsh}。
     *
     * @return 可执行文件路径（未找到时返回 {@code fastsh}，由拉起阶段报可读错误）
     */
    public static String resolveExecutable() {
        String property = System.getProperty(EXE_PROPERTY);
        if (StringUtils.isNotBlank(property)) {
            return property.trim();
        }
        String env = System.getenv(EXE_ENV);
        if (StringUtils.isNotBlank(env)) {
            return env.trim();
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (StringUtils.isNotBlank(localAppData)) {
            Path installed = Path.of(localAppData, "fastsh", "fastsh.exe");
            if (Files.isRegularFile(installed)) {
                return installed.toString();
            }
        }
        return "fastsh";
    }

    /**
     * 解析生效的根目录：系统属性 &gt; 环境变量，均未设置返回 {@code null}。
     *
     * @return 根目录字符串或 {@code null}
     */
    public static String resolveRoot() {
        String property = System.getProperty(ROOT_PROPERTY);
        if (StringUtils.isNotBlank(property)) {
            return property.trim();
        }
        String env = System.getenv(ROOT_ENV);
        if (StringUtils.isNotBlank(env)) {
            return env.trim();
        }
        return null;
    }

    /**
     * 解析毫秒级超时系统属性；未设置或不合法时回落缺省值。
     *
     * @param property    系统属性键
     * @param defaultMs   缺省毫秒值
     * @return 生效毫秒值（不小于下限）
     */
    private static long resolveTimeoutMs(String property, long defaultMs) {
        String raw = System.getProperty(property);
        if (StringUtils.isBlank(raw)) {
            return defaultMs;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value < MIN_TIMEOUT_MS ? defaultMs : value;
        } catch (NumberFormatException ignored) {
            return defaultMs;
        }
    }

    /**
     * 探测本机是否装有 fastsh 可执行文件（配置目录写入前的存在性提示用）。
     *
     * @return 可执行文件存在或可在 PATH 上找到时为 true
     */
    public static boolean isInstalled() {
        String executable = resolveExecutable();
        if (StringUtils.isBlank(executable)) {
            return false;
        }
        Path path = Path.of(executable);
        if (Files.isRegularFile(path)) {
            return true;
        }
        // 相对名（如 fastsh）：在 PATH 各目录下探同名文件。
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return false;
        }
        String[] candidates = System.getProperty("os.name", "").toLowerCase().contains("win")
                ? new String[]{executable, executable + ".exe"}
                : new String[]{executable};
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (StringUtils.isBlank(dir)) {
                continue;
            }
            for (String candidate : candidates) {
                try {
                    if (Files.isRegularFile(Path.of(dir, candidate))) {
                        return true;
                    }
                } catch (RuntimeException ignored) {
                    // PATH 中含不可达目录时继续探测其余目录。
                }
            }
        }
        return false;
    }

    /**
     * 仅用于探测：尝试拉起并握手 fastsh，成功后立即关闭。
     *
     * @return 握手成功时为 true
     */
    public boolean probe() {
        McpClient probeClient = create();
        try {
            probeClient.init();
            return probeClient.isInitialized();
        } catch (RuntimeException failure) {
            log.debug("[fastsh] 探测失败: {}", failure.getMessage());
            return false;
        } finally {
            try {
                probeClient.close();
            } catch (RuntimeException ignored) {
                // 探测收尾失败不影响探测结论。
            }
        }
    }

    /**
     * 校验 fastsh 可执行文件是否存在（不存在时由上层决定是否提示安装）。
     *
     * @return 可执行文件存在时为 true
     * @throws IOException 无法确定存在性时
     */
    public boolean executableExists() throws IOException {
        return isInstalled();
    }
}
