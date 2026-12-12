package com.chua.deeplearning.support.agent.opencode;

import com.chua.deeplearning.support.engine.CliModelRunner;
import com.chua.common.support.utils.PathContainment;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import com.chua.common.support.utils.StringUtils;

/**
 * 独立 {@code opencode serve} 进程生命周期管理器。
 *
 * <p>每个 Agent 拥有自己的管理器与子进程；宿主提供运行目录并决定保留策略。
 * 默认单例仅用于安装探测，不自动选择持久目录或复用磁盘上的外部进程。</p>
 *
 * <h3>启动</h3>
 * <ol>
 *   <li>通过 {@link CliModelRunner#locate} 定位 opencode 可执行文件（显式配置 / PATH / 自动下载）</li>
 *   <li>隔离 XDG 目录，避免读取用户全局 {@code ~/.config/opencode/opencode.jsonc}：
 *       该文件可能包含当前 CLI 版本不识别的 v2 键，直接导致进程启动即退出</li>
 *   <li>预置最小配置，provider 凭据仅经当前子进程环境传入</li>
 *   <li>以 {@code serve --hostname 127.0.0.1 --port <p>} 启动，并注入
 *       {@code OPENCODE_SERVER_PASSWORD} 开启 Basic Auth</li>
 *   <li>轮询 {@code GET /global/health} 直到 {@code healthy=true}，超时或进程提前退出则失败</li>
 * </ol>
 *
 * <p>连接信息只保存在当前实例内存；关闭只结束本实例创建的子进程。
 * 不读取或写入 server.json，也不根据遗留 PID 清理其它进程。</p>
 *
 * <h3>安全说明</h3>
 * <p>server 仅监听回环地址；密码默认随机生成并写入临时目录下的状态文件，供同机调试复用。
 * 该文件属于敏感信息，部署时建议通过 {@code opencode.server.home} 指向受控目录。</p>
 *
 * <h3>可配置项（系统属性）</h3>
 * <ul>
 *   <li>{@code opencode.server.home} — 状态/隔离目录，默认 {@code <cacheRoot>/opencode/server}</li>
 *   <li>{@code opencode.server.port} — 固定端口，默认自动挑选空闲端口</li>
 *   <li>{@code opencode.server.password} — Basic Auth 密码，默认随机生成</li>
 *   <li>{@code opencode.server.username} — Basic Auth 用户名，默认 {@code opencode}</li>
 *   <li>{@code opencode.server.start-timeout-seconds} — 启动等待秒数，默认 90</li>
 * </ul>
 *
 * @author CH
 * @since 4.0.0.50
 */
@Slf4j
public final class OpencodeServerProcess {

    /**
     * 单例
     */
    private static final OpencodeServerProcess INSTANCE = new OpencodeServerProcess();

    /**
     * JSON 读写器
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 健康检查路径（1.19.x）
     */
    private static final String HEALTH_PATH = "/global/health";

    /**
     * 版本/健康探测路径（2.x）
     */
    private static final String INFO_PATH = "/api/info";


    /**
     * 日志目录名
     */
    private static final String LOG_DIRECTORY = "logs";

    /**
     * 日志文件名
     */
    private static final String LOG_FILE = "server.log";

    /**
     * 隔离目录名
     */
    private static final String XDG_DIRECTORY = "xdg";

    /**
     * 隔离配置子目录名
     */
    private static final String XDG_CONFIG = "config";

    /**
     * 隔离数据子目录名
     */
    private static final String XDG_DATA = "data";

    /**
     * 隔离缓存子目录名
     */
    private static final String XDG_CACHE = "cache";

    /**
     * 隔离状态子目录名
     */
    private static final String XDG_STATE = "state";

    /**
     * opencode 在 XDG 目录下的固定子目录名
     */
    private static final String OPENCODE_SUBDIRECTORY = "opencode";

    /**
     * 最小配置文件名
     */
    private static final String CONFIG_FILE = "opencode.json";

    /**
     * 配置里指定 bash 工具执行 shell 的键名（opencode 原生键）
     */
    private static final String CONFIG_SHELL_KEY = "shell";


    /**
     * 系统属性：固定端口
     */
    private static final String PROP_PORT = "opencode.server.port";

    /**
     * 系统属性：Basic Auth 密码
     */
    private static final String PROP_PASSWORD = "opencode.server.password";

    /**
     * 系统属性：Basic Auth 用户名
     */
    private static final String PROP_USERNAME = "opencode.server.username";

    /**
     * 系统属性：Windows 下 opencode 子进程使用的 bash 可执行文件路径。
     * 未设置时按常见安装位置与 PATH 推导。
     */
    private static final String PROP_BASH_PATH = "opencode.server.bash-path";

    /**
     * 环境变量：opencode bash 工具使用的 shell
     */
    private static final String ENV_SHELL = "SHELL";

    /**
     * 环境变量：opencode 内置 Git Bash 探测的显式路径（官方机制）。
     *
     * <p>opencode 内部按「该变量 → PATH 上 git.exe 推导」定位 Git Bash，
     * 供 less/diff 等辅助链路使用；bash 工具的执行 shell 则读合并配置的
     * {@code shell} 键（见 {@link #prepareConfig}）。</p>
     */
    private static final String ENV_GIT_BASH_PATH = "OPENCODE_GIT_BASH_PATH";

    /**
     * 系统属性：启动等待秒数
     */
    private static final String PROP_START_TIMEOUT = "opencode.server.start-timeout-seconds";

    /**
     * 环境变量：Basic Auth 密码（与 opencode 官方一致）
     */
    private static final String ENV_PASSWORD = "OPENCODE_SERVER_PASSWORD";

    /**
     * 环境变量：Basic Auth 用户名
     */
    private static final String ENV_USERNAME = "OPENCODE_SERVER_USERNAME";

    /**
     * 默认 Basic Auth 用户名
     */
    private static final String DEFAULT_USERNAME = "opencode";

    /**
     * 必须从子进程环境中剔除的宿主环境变量。
     *
     * <p>背景（2026-11-17 真机定位）：宿主进程若是从另一个 opencode 客户端（OpenChamber
     * 桌面端/终端）里拉起的，会继承它的 {@code OPENCODE_CONFIG} / {@code OPENCODE_SESSION_ID}。
     * 子进程于是把**别人的**受管配置当自己的配置加载（该文件里的插件路径在本进程不可用，
     * 加载即失败），项目 {@code opencode.json} 里的 provider 段随之丢失，
     * 表现为 {@code SessionRunnerModel.ModelUnavailableError: Model unavailable: agnes/agnes-3.0-flash}
     * ——模型明明存在、密钥也在。</p>
     *
     * <p>本进程的配置口径是「隔离 XDG 目录 + 项目 opencode.json」，与宿主无关，
     * 因此这些变量一律清掉，避免宿主把自己的会话/配置塞给子进程。</p>
     */
    private static final String[] HOST_OPENCODE_ENV = {
            "OPENCODE_CONFIG",
            "OPENCODE_CONFIG_DIR",
            "OPENCODE_CONFIG_CONTENT",
            "OPENCODE_SESSION_ID",
            "OPENCODE_CWD",
            "OPENCODE_TERMINAL"
    };

    /** Noncredential environment required by the native executable and configured tools. */
    private static final Set<String> INHERITED_ENVIRONMENT = Set.of("PATH", "PATHEXT", "SYSTEMROOT", "WINDIR",
            "TEMP", "TMP", "APPDATA", "LOCALAPPDATA", "USERPROFILE", "HOME", "HOMEDRIVE", "HOMEPATH",
            "LANG", "LC_ALL", "LC_CTYPE", "TZ", "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY",
            "SSL_CERT_FILE", "SSL_CERT_DIR", "NODE_EXTRA_CA_CERTS", "PROGRAMDATA", "PROGRAMFILES",
            "PROGRAMFILES(X86)");

    /**
     * 默认启动等待秒数
     */
    private static final long DEFAULT_START_TIMEOUT_SECONDS = 90L;

    /**
     * 健康检查轮询间隔（毫秒）
     */
    private static final long HEALTH_POLL_MILLIS = 500L;

    /**
     * 健康检查单次超时
     */
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(5L);

    /**
     * 关闭进程等待秒数
     */
    private static final long SHUTDOWN_WAIT_SECONDS = 5L;

    /**
     * 日志文件体积上限（超过则启动前清空）
     */
    private static final long LOG_MAX_BYTES = 8L * 1024L * 1024L;

    /**
     * 启动失败时回显的日志尾部字节数
     */
    private static final int LOG_TAIL_BYTES = 4096;

    /**
     * 健康探测客户端（连接超时短，避免拖慢启动）
     */
    private static final HttpClient PROBE = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3L))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    /**
     * 可用性失败冷却时长（毫秒）。
     *
     * <p>一次启动失败（含联网下载失败）要花掉十几秒到九十秒，如果每次创建 Agent 都重试，
     * 会话请求会被反复拖住。冷却期内 {@link #tryEnsureStarted(boolean)} 直接按失败返回，
     * 让调用方立刻走降级，冷却到期后再给一次机会。</p>
     */
    private static final long FAILURE_COOLDOWN_MILLIS = 60_000L;

    /**
     * 生命周期锁
     */
    private final Object lock = new Object();

    /**
     * 当前可用服务信息
     */
    private volatile ServerInfo info;

    /**
     * 当前托管的子进程（复用外部遗留进程时为 null）
     */
    private volatile Process process;

    /**
     * 最近一次可用性失败时间（毫秒时间戳，0 表示从未失败）
     */
    private volatile long lastFailureAt;

    /**
     * 最近一次可用性失败原因
     */
    private volatile String lastError;

    /**
     * 是否正在准备（下载 / 启动）中
     */
    private volatile boolean preparing;

    /**
     * 是否已注册 JVM 关闭钩子
     */
    private boolean shutdownHooked;

    /**
     * 上层登记的 provider 凭据：provider 标识 -> apiKey。
     *
     * <p>只接受当前调用方显式登记的凭据，并在启动时注入独立子进程。</p>
     */
    private final Map<String, String> providerCredentials = new LinkedHashMap<>();

    /** Explicit host lease directory; null until the owning Agent attaches it. */
    private volatile Path stateDirectory;

    /** Real business workspace remains the native process and tool cwd. */
    private volatile Path executionWorkspace;

    /** Final managed overlay, read by OpenCode after project configuration. */
    private volatile String configContent;

    /** Credential identities installed in this instance's current process. */
    private volatile Set<String> injectedProviderIds = Set.of();

    /**
     * 工具类构造：仅允许单例
     */
    private OpencodeServerProcess() {
    }

    /**
     * 获取单例。
     *
     * @return 单例
     */
    public static OpencodeServerProcess getInstance() {
        return INSTANCE;
    }

    /** @return an unstarted manager owned exclusively by one Agent */
    public static OpencodeServerProcess create() {
        return new OpencodeServerProcess();
    }

    /**
     * Attaches the leased runtime directory and an in-memory final overlay.
     * No directory, credential or state file is written by this attachment.
     * @param directory existing directory selected by the state provider
     * @param workspace authorized existing business workspace
     * @param content final managed configuration, without literal credentials
     */
    public void configure(Path directory, Path workspace, String content) {
        if (directory == null || !Files.isDirectory(directory)
                || workspace == null || !Files.isDirectory(workspace)) {
            throw new IllegalArgumentException("OpenCode requires existing runtime and workspace directories");
        }
        Path selected = directory.toAbsolutePath().normalize();
        Path cwd = workspace.toAbsolutePath().normalize();
        synchronized (lock) {
            boolean changed = !selected.equals(stateDirectory) || !cwd.equals(executionWorkspace)
                    || !java.util.Objects.equals(content, configContent);
            if (changed) {
                destroyCurrent();
            }
            stateDirectory = selected;
            executionWorkspace = cwd;
            configContent = content;
        }
    }

    /**
     * 确保 server 可用（必要时启动或重启）。
     *
     * @return 可用服务信息
     */
    public ServerInfo ensureStarted() {
        return ensureStarted(true);
    }

    /**
     * 确保 server 可用（必要时启动或重启），可控制是否允许联网下载。
     *
     * @param allowDownload 缺失可执行文件时是否允许自动下载安装
     * @return 可用服务信息
     * @throws IllegalStateException 不可用
     */
    public ServerInfo ensureStarted(boolean allowDownload) {
        synchronized (lock) {
            ServerInfo current = info;
            if (current != null && isHealthy(current)) {
                if (coversRegisteredProviders()) {
                    clearFailure();
                    return current;
                }
                log.info("[opencode] 正在运行的 server 未注入最新 provider 凭据，重启以补全: {}",
                        missingProviders());
                destroyCurrent();
            }
            destroyCurrent();
            preparing = true;
            try {
                info = start(allowDownload);
                clearFailure();
                return info;
            } catch (RuntimeException e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                lastFailureAt = System.currentTimeMillis();
                throw e;
            } finally {
                preparing = false;
            }
        }
    }

    /**
     * 尝试确保 server 可用，失败时不抛异常而是返回 {@code null}。
     *
     * <p>用于«创建 Agent 时的引擎降级判断»：失败会在
     * {@link #availability()} 的 {@code reason} 里保留最近一次原因，
     * 并在 {@link #FAILURE_COOLDOWN_MILLIS} 内直接快速失败，
     * 避免每轮会话都重复等待一次启动/下载。</p>
     *
     * @param allowDownload 缺失可执行文件时是否允许自动下载安装
     * @return 可用服务信息；不可用返回 {@code null}
     */
    public ServerInfo tryEnsureStarted(boolean allowDownload) {
        if (!allowDownload && probeBinary() == null) {
            lastError = "未安装 opencode CLI，且已关闭自动下载";
            lastFailureAt = System.currentTimeMillis();
            return null;
        }
        long failedAt = lastFailureAt;
        if (failedAt > 0L && System.currentTimeMillis() - failedAt < FAILURE_COOLDOWN_MILLIS
                && !isHealthy(info)) {
            return null;
        }
        try {
            return ensureStarted(allowDownload);
        } catch (Exception e) {
            log.warn("[opencode] 可用性检查失败（本次降级处理）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 当前可用性快照（不触发下载，不阻塞）。
     *
     * <p>管理台用它展示：是否已安装、二进制路径、server 是否就绪、是否正在准备、
     * 最近一次失败原因。健康探测只在已存在服务信息时发一次短超时请求。</p>
     *
     * @return 可用性快照
     */
    public Availability availability() {
        Path binary = probeBinary();
        ServerInfo current = info;
        ServerInfo candidate = current;
        boolean ready = candidate != null && isHealthy(candidate);
        if (ready) {
            info = candidate;
        }
        long failedAt = lastFailureAt;
        boolean coolingDown = failedAt > 0L
                && System.currentTimeMillis() - failedAt < FAILURE_COOLDOWN_MILLIS;
        return new Availability(binary != null,
                binary == null ? null : binary.toString(),
                ready,
                preparing,
                !ready && (binary == null || coolingDown),
                lastError,
                ready ? candidate.baseUrl() : null);
    }

    /**
     * 只探测本机已安装的可执行文件，不触发下载。
     *
     * @return 可执行文件；未安装返回 {@code null}
     */
    public Path probeBinary() {
        try {
            return preferRunnable(CliModelRunner.probe(CliModelRunner.opencode()));
        } catch (Exception e) {
            log.debug("[opencode] 探测可执行文件失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 清除失败记录（例如管理员手动触发重新下载后）。
     */
    public void clearFailure() {
        lastFailureAt = 0L;
        lastError = null;
    }

    /**
     * 关闭托管进程（JVM 退出钩子与显式调用共用）。
     */
    public void shutdown() {
        synchronized (lock) {
            if (process == null) {
                return;
            }
            destroyCurrent();
        }
    }

    /** @return whether this manager still owns the child that holds pending native requests */
    public boolean isRunning() {
        synchronized (lock) {
            return process != null && process.isAlive() && info != null;
        }
    }

    /**
     * 探测健康状态。
     *
     * @param candidate 候选服务信息
     * @return 是否健康
     */
    public boolean isHealthy(ServerInfo candidate) {
        if (candidate == null || candidate.baseUrl() == null || candidate.baseUrl().isBlank()) {
            return false;
        }
        // 1.19.x：/global/health 返回 {"healthy":true}
        if (probe(candidate, HEALTH_PATH, "healthy")) {
            return true;
        }
        // 2.x：/global/health 交给前端 SPA（HTML），健康信息在 /api/info 的 version/pid 上
        return probe(candidate, INFO_PATH, "version");
    }

    /**
     * 探测一个 JSON 健康字段。
     *
     * @param candidate 候选服务信息
     * @param path      接口路径
     * @param field     必须存在的字段名
     * @return 是否为健康响应
     */
    private boolean probe(ServerInfo candidate, String path, String field) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(candidate.baseUrl() + path))
                    .timeout(HEALTH_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET();
            if (candidate.authorization() != null) {
                builder.header("Authorization", candidate.authorization());
            }
            HttpResponse<String> response = PROBE.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return false;
            }
            JsonNode node = MAPPER.readTree(response.body());
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) {
                return false;
            }
            // healthy 是布尔契约；version 只要求存在（文本）
            return !"healthy".equals(field) || value.asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 启动一个 server 并等待健康。
     *
     * @param allowDownload 缺失可执行文件时是否允许自动下载安装
     * @return 服务信息
     */
    private ServerInfo start(boolean allowDownload) {
        Path binary = resolveBinary(allowDownload);
        Path home = home();
        Path configHome = prepareDirectory(home.resolve(XDG_DIRECTORY).resolve(XDG_CONFIG));
        Path dataHome = prepareDirectory(home.resolve(XDG_DIRECTORY).resolve(XDG_DATA));
        Path cacheHome = prepareDirectory(home.resolve(XDG_DIRECTORY).resolve(XDG_CACHE));
        Path stateHome = prepareDirectory(home.resolve(XDG_DIRECTORY).resolve(XDG_STATE));
        Path logDirectory = prepareDirectory(home.resolve(LOG_DIRECTORY));
        prepareConfig(configHome);
        Path logFile = logDirectory.resolve(LOG_FILE);
        truncateLogIfNeeded(logFile);

        String username = resolveUsername();
        String password = resolvePassword();
        int port = resolvePort();
        ServerInfo candidate = new ServerInfo("http://127.0.0.1:" + port, username, password, true);

        ProcessBuilder builder = new ProcessBuilder(buildCommand(binary, port));
        builder.directory(executionWorkspace.toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));
        Map<String, String> environment = builder.environment();
        environment.keySet().removeIf(key -> !INHERITED_ENVIRONMENT.contains(key.toUpperCase(Locale.ROOT)));
        environment.put(ENV_PASSWORD, password);
        environment.put(ENV_USERNAME, username);
        environment.put("XDG_CONFIG_HOME", configHome.toString());
        environment.put("XDG_DATA_HOME", dataHome.toString());
        environment.put("XDG_CACHE_HOME", cacheHome.toString());
        environment.put("XDG_STATE_HOME", stateHome.toString());
        environment.put("OPENCODE_DISABLE_AUTOUPDATE", "true");
        // 宿主（可能是另一个 opencode 客户端）把自己的配置/会话塞进了环境变量，
        // 子进程会当成自己的加载而解析失败 → 见 HOST_OPENCODE_ENV 的说明。
        for (String key : HOST_OPENCODE_ENV) {
            environment.remove(key);
        }
        if (StringUtils.isNotBlank(configContent)) {
            environment.put("OPENCODE_CONFIG_CONTENT", configContent);
        }
        // 2.x 只从 provider 声明的 env 变量取密钥（auth.json 在 2.x 不再生效），
        // 变量名必须与 OpencodeProjectConfig#providerEnvName 写入 provider.env 的一致。
        List<String> injectedProviders = new ArrayList<>();
        synchronized (providerCredentials) {
            providerCredentials.forEach((providerId, apiKey) -> environment.put(
                    OpencodeProjectConfig.providerEnvName(providerId), apiKey));
            injectedProviders.addAll(providerCredentials.keySet());
        }
        applyShellEnvironment(environment);

        log.info("[opencode] 启动 server: {} (port={}, log={})", binary, port, logFile);
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IllegalStateException("启动 opencode server 失败: " + e.getMessage(), e);
        }
        registerShutdownHook();
        if (!awaitHealthy(candidate)) {
            destroyCurrent();
            throw new IllegalStateException("opencode server 启动失败（健康检查未通过）");
        }
        injectedProviderIds = Set.copyOf(injectedProviders);
        log.info("[opencode] server 就绪: {}", candidate.baseUrl());
        return candidate;
    }

    /**
     * 定位可真正被 {@link ProcessBuilder} 执行的文件。
     *
     * <p>Windows 上 npm 会同时生成 {@code opencode}（Unix sh 脚本）、{@code opencode.cmd}
     * 与 {@code opencode.ps1}。{@link CliModelRunner#locate} 的 PATH 探测会先命中无扩展名的
     * sh 脚本，直接执行会报 {@code error=193}，这里改为优先选择 {@code .cmd}/{@code .exe}。</p>
     *
     * @param allowDownload 缺失时是否允许自动下载安装
     * @return 可执行文件
     */
    private Path resolveBinary(boolean allowDownload) {
        Path binary = allowDownload
                ? CliModelRunner.locate(CliModelRunner.opencode())
                : CliModelRunner.probe(CliModelRunner.opencode());
        if (binary == null) {
            throw new IllegalStateException("未安装 opencode CLI，且已关闭自动下载"
                    + "（可设置 -Ddeeplearning.cli.opencode.bin 指向可执行文件）");
        }
        return preferRunnable(binary);
    }

    /**
     * 优先返回 Windows 上真正可被 {@link ProcessBuilder} 执行的文件。
     *
     * @param binary 原始定位结果
     * @return 可执行文件；入参为 {@code null} 时返回 {@code null}
     */
    private static Path preferRunnable(Path binary) {
        if (binary == null || !CliModelRunner.isWindows()) {
            return binary;
        }
        String fileName = binary.getFileName().toString().toLowerCase();
        if (fileName.endsWith(".exe") || fileName.endsWith(".cmd")
                || fileName.endsWith(".bat") || fileName.endsWith(".com")) {
            return binary;
        }
        Path cmd = binary.resolveSibling(binary.getFileName() + ".cmd");
        if (Files.isRegularFile(cmd)) {
            log.debug("[opencode] 命中 npm 包装脚本: {}", cmd);
            return cmd;
        }
        Path exe = binary.resolveSibling(binary.getFileName() + ".exe");
        if (Files.isRegularFile(exe)) {
            return exe;
        }
        return binary;
    }

    /**
     * 构造启动命令。
     *
     * <p>Windows 上通过 npm 安装的 opencode 通常只有 {@code opencode.cmd} 包装脚本，
     * 而 {@link ProcessBuilder} 直接执行 {@code .cmd}/{@code .bat} 会报
     * “不是有效的 Win32 应用程序”，因此这里统一用 {@code cmd /c} 包裹。</p>
     *
     * @param binary 可执行文件
     * @param port   监听端口
     * @return 命令列表
     */
    private List<String> buildCommand(Path binary, int port) {
        List<String> command = new ArrayList<>();
        String fileName = binary.getFileName().toString().toLowerCase();
        if (fileName.endsWith(".cmd") || fileName.endsWith(".bat")) {
            String comspec = System.getenv("COMSPEC");
            command.add((StringUtils.isBlank(comspec)) ? "cmd.exe" : comspec);
            command.add("/c");
        }
        command.add(binary.toString());
        command.add("serve");
        command.add("--hostname");
        command.add("127.0.0.1");
        command.add("--port");
        command.add(String.valueOf(port));
        command.add("--print-logs");
        command.add("--log-level");
        command.add("WARN");
        return command;
    }

    /**
     * 等待健康检查通过。
     *
     * @param candidate 服务信息
     * @return 是否健康
     */
    private boolean awaitHealthy(ServerInfo candidate) {
        long timeoutSeconds = resolveStartTimeoutSeconds();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        Process current = process;
        while (System.nanoTime() < deadline) {
            if (current != null && !current.isAlive()) {
                log.warn("[opencode] server 进程提前退出，exitCode={}", current.exitValue());
                return false;
            }
            if (isHealthy(candidate)) {
                return true;
            }
            try {
                Thread.sleep(HEALTH_POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * 销毁当前托管进程（含子进程树）。
     */
    private void destroyCurrent() {
        Process current = process;
        process = null;
        info = null;
        injectedProviderIds = Set.of();
        if (current == null) {
            return;
        }
        try {
            current.descendants().forEach(handle -> {
                try {
                    handle.destroyForcibly();
                } catch (Exception e) {
                    log.debug("[opencode] 强制结束子进程失败: {}", e.getMessage());
                }
            });
            current.destroy();
            if (!current.waitFor(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                current.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            current.destroyForcibly();
        } catch (Exception e) {
            log.warn("[opencode] 停止 server 进程失败: {}", e.getMessage());
        } finally {
        }
    }

    /**
     * 注册 JVM 关闭钩子（仅一次）。
     */
    private void registerShutdownHook() {
        if (shutdownHooked) {
            return;
        }
        synchronized (lock) {
            if (shutdownHooked) {
                return;
            }
            // 关闭钩子已移除：资源清理交由 try-finally 或调用方
            shutdownHooked = true;
        }
    }

    /**
     * 托管根目录。
     *
     * @return 目录
     */
    private Path home() {
        Path directory = stateDirectory;
        if (directory == null) {
            throw new IllegalStateException("OpenCode runtime state must be supplied by its owning Agent");
        }
        return directory;
    }

    /**
     * 创建并返回目录。
     *
     * @param directory 目录
     * @return 目录
     */
    private Path prepareDirectory(Path directory) {
        try {
            PathContainment.requireUnaliased(home(), directory);
            Files.createDirectories(directory);
            PathContainment.requireUnaliased(home(), directory);
            return directory;
        } catch (IOException e) {
            throw new IllegalStateException("创建 opencode 目录失败: " + directory, e);
        }
    }

    /**
     * 写入最小配置，避免继承用户全局配置中的不兼容键。
     *
     * <p>Windows 下同时把解析到的 Git Bash 路径写为配置的 {@code shell} 键：
     * opencode 1.18.x 的 bash 工具按「合并配置的 shell 键 → 环境变量 COMSPEC
     * 兜底 cmd.exe」选择执行 shell，缺省即落 cmd.exe。已有配置文件时只补缺失的
     * {@code shell} 键，其余内容（含用户已显式配置的 shell）不动。</p>
     *
     * @param configHome 隔离配置根
     */
    private void prepareConfig(Path configHome) {
        Path directory = prepareDirectory(configHome.resolve(OPENCODE_SUBDIRECTORY));
        Path configFile = PathContainment.requireUnaliased(home(), directory.resolve(CONFIG_FILE));
        String shell = windowsShellForConfig();
        if (StringUtils.isNotBlank(configContent)) {
            try {
                JsonNode parsed = MAPPER.readTree(configContent);
                if (!(parsed instanceof com.fasterxml.jackson.databind.node.ObjectNode config)) {
                    throw new IllegalArgumentException("OpenCode runtime configuration must be an object");
                }
                if (shell != null && !config.has(CONFIG_SHELL_KEY)) {
                    config.put(CONFIG_SHELL_KEY, shell);
                }
                // The native v2 session API reads files, including in 1.19.x.
                // Literal platform credentials remain exclusively in the child environment.
                Files.writeString(configFile, MAPPER.writeValueAsString(config), StandardCharsets.UTF_8);
                return;
            } catch (IOException failure) {
                throw new IllegalStateException("OpenCode runtime configuration could not be prepared", failure);
            }
        }
        if (!Files.exists(configFile)) {
            Map<String, Object> config = new LinkedHashMap<>();
            config.put("$schema", "https://opencode.ai/config.json");
            if (shell != null) {
                config.put(CONFIG_SHELL_KEY, shell);
            }
            try {
                Files.writeString(configFile, MAPPER.writeValueAsString(config), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("写入 opencode 最小配置失败: " + configFile, e);
            }
            return;
        }
        ensureShellKey(configFile, shell);
    }

    /**
     * Windows 下写入配置 {@code shell} 键的 bash 路径（正斜杠形式）。
     *
     * @return bash 路径；非 Windows 或未找到 bash 时返回 {@code null}
     */
    private static String windowsShellForConfig() {
        if (!CliModelRunner.isWindows()) {
            return null;
        }
        Path bash = resolveWindowsBashPath();
        return bash == null ? null : bash.toString().replace('\\', '/');
    }

    /**
     * 确保已有全局配置带 {@code shell} 键。
     *
     * <p>仅当配置缺该键且本机解析到 bash 时补写；配置不是合法 JSON 对象、
     * 或用户已显式配置 shell 时保持原样，绝不覆盖用户内容。</p>
     *
     * @param configFile 全局配置文件
     * @param shell      待补写的 shell 路径；空白表示跳过
     */
    private static void ensureShellKey(Path configFile, String shell) {
        if (shell == null || shell.isBlank()) {
            return;
        }
        try {
            JsonNode node = MAPPER.readTree(Files.readString(configFile, StandardCharsets.UTF_8));
            if (!(node instanceof com.fasterxml.jackson.databind.node.ObjectNode object)) {
                return;
            }
            JsonNode existing = object.get(CONFIG_SHELL_KEY);
            if (existing != null && existing.isTextual() && !existing.asText("").isBlank()) {
                return;
            }
            object.put(CONFIG_SHELL_KEY, shell);
            Files.writeString(configFile, MAPPER.writeValueAsString(object), StandardCharsets.UTF_8);
            log.info("[opencode] 已在全局配置补写 shell={}", shell);
        } catch (Exception e) {
            log.warn("[opencode] 补写全局配置 shell 键失败（bash 工具可能退回 cmd.exe）: {}", e.getMessage());
        }
    }

    /**
     * 登记一个 provider 的 API 密钥。
     *
     * <p>这里做两件事：写进隔离数据目录的 {@code auth.json}（CLI run 模式用），
     * 并记为子进程环境变量（2.x 从 provider 的 {@code env} 声明里读）。1.x 的
     * serve 模式两者都不消费，密钥由 {@link OpencodeProjectConfig} 写进项目配置的
     * 1.x 段 {@code options.apiKey}（工作区为运行期隔离目录，非受版本控制仓库）。</p>
     *
     * <p>环境变量只能在启动子进程时注入，因此凭据发生变化且 server 已在运行时，
     * 直接销毁当前进程，交给下一次 {@link #ensureStarted(boolean)} 用新环境变量重启；
     * 否则会继续用旧凭据（表现为 {@code Model unavailable} 或 401）。</p>
     *
     * @param providerId provider 标识（{@code provider/model} 中斜杠前的部分）
     * @param apiKey     API 密钥；空白表示忽略
     */
    public void providerCredential(String providerId, String apiKey) {
        if (StringUtils.isBlank(providerId) || StringUtils.isBlank(apiKey)) {
            return;
        }
        boolean changed;
        synchronized (providerCredentials) {
            changed = !apiKey.trim().equals(providerCredentials.put(providerId.trim(), apiKey.trim()));
        }
        if (!changed) {
            return;
        }
        synchronized (lock) {
            if (process == null) {
                return;
            }
            log.info("[opencode] provider 凭据已变更，重启 server 以注入环境变量 {}",
                    OpencodeProjectConfig.providerEnvName(providerId.trim()));
            destroyCurrent();
        }
    }

    /**
     * 当前已登记的 provider 凭据快照。
     *
     * <p>供配置生成器把密钥写进 1.x 段 {@code options.apiKey}（1.x serve 模式不
     * 消费 auth.json，也不读环境变量，只能随项目配置下发）。</p>
     *
     * @return provider 标识 -&gt; API 密钥（只读副本）
     */
    public Map<String, String> providerCredentials() {
        synchronized (providerCredentials) {
            return new LinkedHashMap<>(providerCredentials);
        }
    }

    /**
     * Windows 下为 opencode 子进程注入 shell 相关环境变量。
     *
     * <p>opencode 1.18.x 的 bash 工具在 Windows 上按「合并配置的 shell 键 →
     * 环境变量 COMSPEC 兜底 cmd.exe」选择执行 shell，<b>不读取 SHELL</b>
     * （SHELL 仅影响 Pty 终端会话）。shell 键由 {@link #prepareConfig} 写入
     * 隔离全局配置；这里再注入官方 Git Bash 探测变量 {@code OPENCODE_GIT_BASH_PATH}
     * 与修正后的 {@code SHELL}，覆盖 less/diff 等辅助链路与终端会话。</p>
     *
     * <p>若机器级 {@code SHELL} 被设为 cmd.exe/powershell，bash 工具虽不直接读它，
     * 但终端会话会受影响，这里一并修正为真实存在的 Git Bash；可通过系统属性
     * {@code opencode.server.bash-path} 显式指定 bash 路径。</p>
     *
     * @param environment 子进程环境变量
     */
    private static void applyShellEnvironment(Map<String, String> environment) {
        if (!CliModelRunner.isWindows()) {
            return;
        }
        Path bash = resolveWindowsBashPath();
        if (bash != null) {
            environment.put(ENV_GIT_BASH_PATH, bash.toString());
        }
        String current = environment.get(ENV_SHELL);
        if (current != null && !isCmdLikeShell(current)) {
            // 已是 bash 类 shell，尊重现有配置
            return;
        }
        if (bash == null) {
            if (current != null) {
                log.warn("[opencode] SHELL={} 指向 cmd/powershell 且未找到可用的 Git Bash，"
                        + "bash 工具可能无法执行命令；可通过 -D{} 指定 bash 路径",
                        current, PROP_BASH_PATH);
            }
            return;
        }
        environment.put(ENV_SHELL, bash.toString());
        log.info("[opencode] 已为子进程设置 SHELL={}、{}={}（原 SHELL: {}）",
                bash, ENV_GIT_BASH_PATH, bash, current);
    }

    /**
     * 判断 shell 路径是否为 cmd/powershell 类（会使 opencode bash 工具失效的 shell）。
     *
     * @param shell shell 路径
     * @return 是否 cmd/powershell 类
     */
    private static boolean isCmdLikeShell(String shell) {
        String lower = shell.toLowerCase(Locale.ROOT);
        return lower.contains("cmd.exe") || lower.contains("powershell") || lower.contains("pwsh");
    }

    /**
     * 解析 Windows 下可用的 Git Bash 路径。
     *
     * <p>优先级：系统属性 {@code opencode.server.bash-path} 显式指定 →
     * 常见安装位置（Program Files / LocalAppData）→ PATH 上 git.exe 推导。
     * 仅返回真实存在的常规文件。</p>
     *
     * @return bash 可执行文件；找不到返回 {@code null}
     */
    private static Path resolveWindowsBashPath() {
        String configured = System.getProperty(PROP_BASH_PATH);
        if (configured != null && !configured.isBlank()) {
            Path configuredPath = Paths.get(configured.trim());
            if (Files.isRegularFile(configuredPath)) {
                return configuredPath;
            }
            log.warn("[opencode] 系统属性 {} 指定的路径不存在: {}", PROP_BASH_PATH, configured);
        }
        String[] candidates = {
                "C:\\Program Files\\Git\\bin\\bash.exe",
                "C:\\Program Files (x86)\\Git\\bin\\bash.exe",
                "C:\\Program Files\\Git\\usr\\bin\\bash.exe"
        };
        for (String candidate : candidates) {
            Path path = Paths.get(candidate);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank()) {
            Path path = Paths.get(localAppData.trim(), "Programs", "Git", "bin", "bash.exe");
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            for (String dir : pathEnv.split(";")) {
                if (dir == null || dir.isBlank()) {
                    continue;
                }
                Path gitExe = Paths.get(dir.trim(), "git.exe");
                if (!Files.isRegularFile(gitExe) || gitExe.getParent() == null) {
                    continue;
                }
                Path gitRoot = gitExe.getParent().getParent();
                if (gitRoot == null) {
                    continue;
                }
                Path bash = gitRoot.resolve("bin").resolve("bash.exe");
                if (Files.isRegularFile(bash)) {
                    return bash;
                }
                bash = gitRoot.resolve("usr").resolve("bin").resolve("bash.exe");
                if (Files.isRegularFile(bash)) {
                    return bash;
                }
            }
        }
        return null;
    }

    /**
     * 日志过大时清空，避免无限增长。
     *
     * @param logFile 日志文件
     */
    private static void truncateLogIfNeeded(Path logFile) {
        try {
            if (Files.exists(logFile) && Files.size(logFile) > LOG_MAX_BYTES) {
                Files.delete(logFile);
            }
        } catch (IOException e) {
            log.debug("[opencode] 清理日志失败: {}", e.getMessage());
        }
    }

    /**
     * 解析启动等待秒数。
     *
     * @return 秒数
     */
    private static long resolveStartTimeoutSeconds() {
        String prop = System.getProperty(PROP_START_TIMEOUT);
        if (StringUtils.isBlank(prop)) {
            return DEFAULT_START_TIMEOUT_SECONDS;
        }
        try {
            long value = Long.parseLong(prop.trim());
            return value > 0 ? value : DEFAULT_START_TIMEOUT_SECONDS;
        } catch (NumberFormatException e) {
            return DEFAULT_START_TIMEOUT_SECONDS;
        }
    }

    /**
     * 解析 Basic Auth 用户名。
     *
     * @return 用户名
     */
    private static String resolveUsername() {
        String prop = System.getProperty(PROP_USERNAME);
        if (StringUtils.isNotBlank(prop)) {
            return prop.trim();
        }
        String env = System.getenv(ENV_USERNAME);
        if (StringUtils.isNotBlank(env)) {
            return env.trim();
        }
        return DEFAULT_USERNAME;
    }

    /**
     * 解析 Basic Auth 密码。
     *
     * @return 密码
     */
    private static String resolvePassword() {
        String prop = System.getProperty(PROP_PASSWORD);
        if (StringUtils.isNotBlank(prop)) {
            return prop.trim();
        }
        String env = System.getenv(ENV_PASSWORD);
        if (StringUtils.isNotBlank(env)) {
            return env.trim();
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 解析监听端口。
     *
     * @return 端口
     */
    private static int resolvePort() {
        String prop = System.getProperty(PROP_PORT);
        if (StringUtils.isNotBlank(prop)) {
            try {
                int value = Integer.parseInt(prop.trim());
                if (value > 0 && value <= 65535) {
                    return value;
                }
            } catch (NumberFormatException e) {
                log.warn("[opencode] 忽略非法端口配置: {}", prop);
            }
        }
        try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException("分配 opencode server 端口失败", e);
        }
    }

    /**
     * 当前已登记但未注入到运行中 server 的 provider。
     *
     * @return provider 标识列表，空表示全部已覆盖
     */
    private List<String> missingProviders() {
        Set<String> injected = injectedProviderIds;
        List<String> missing = new ArrayList<>();
        synchronized (providerCredentials) {
            for (String providerId : providerCredentials.keySet()) {
                if (!injected.contains(providerId)) {
                    missing.add(providerId);
                }
            }
        }
        return missing;
    }

    /**
     * 运行中的 server 是否已注入全部已登记 provider 的密钥。
     *
     * @return 全部覆盖返回 true
     */
    private boolean coversRegisteredProviders() {
        return missingProviders().isEmpty();
    }

    /**
     * 读取日志尾部，用于启动失败诊断。
     *
     * @param logFile 日志文件
     * @return 尾部内容
     */
    private static String tailLog(Path logFile) {
        if (!Files.isRegularFile(logFile)) {
            return "（无日志文件）";
        }
        try (InputStream input = Files.newInputStream(logFile)) {
            long size = Files.size(logFile);
            long skip = Math.max(size - LOG_TAIL_BYTES, 0L);
            input.skipNBytes(skip);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "（读取日志失败: " + e.getMessage() + "）";
        }
    }

    /**
     * 可用性快照（供管理台展示与降级判断，不含凭据）。
     *
     * @param installed 本机是否已安装 opencode CLI
     * @param binary    可执行文件路径；未安装为 {@code null}
     * @param serverReady 常驻 server 是否已就绪（健康检查通过）
     * @param preparing 是否正在下载 / 启动
     * @param degraded  是否已判定为不可用（未安装，或最近一次失败仍在冷却期）
     * @param reason    最近一次失败原因
     * @param baseUrl   已就绪时的服务地址
     */
    public record Availability(boolean installed, String binary, boolean serverReady,
                               boolean preparing, boolean degraded, String reason,
                               String baseUrl) {
    }

    /**
     * 服务信息。
     *
     * @param baseUrl  基地址
     * @param username Basic Auth 用户名
     * @param password Basic Auth 密码
     * @param managed  是否由当前 JVM 托管（false 表示复用遗留进程）
     */
    public record ServerInfo(String baseUrl, String username, String password, boolean managed) {

        /**
         * 构造 Basic Auth 头值。
         *
         * @return 头值；无密码返回 null
         */
        public String authorization() {
            if (StringUtils.isBlank(password)) {
                return null;
            }
            String user = (StringUtils.isBlank(username)) ? DEFAULT_USERNAME : username;
            String raw = user + ":" + password;
            return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }

        /**
         * 创建绑定到指定工作目录的 HTTP 客户端。
         *
         * @param directory 工作目录
         * @return 客户端
         */
        public OpencodeHttpClient newClient(String directory) {
            return new OpencodeHttpClient(baseUrl, username, password, directory);
        }
    }}
