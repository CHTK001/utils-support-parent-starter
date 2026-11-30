package com.chua.common.support.lang.cmd;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.annotations.SpiDefault;
import com.chua.common.support.utils.IoUtils;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.ThreadUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 基于 {@link ProcessBuilder} 的默认命令执行器实现。
 *
 * <p>作为 SPI 的默认实现（{@code @Spi("process")}, {@code @SpiDefault}），
 * 通过 Java 原生 {@link ProcessBuilder} 与 {@link Runtime} 机制执行系统命令。</p>
 *
 * <h3>特性：</h3>
 * <ul>
 *   <li>支持同步执行命令</li>
 *   <li>支持超时终止（超时后强制 {@link Process#destroyForcibly()}）</li>
 *   <li>支持异步执行（内部线程池）</li>
 *   <li>支持通过 {@link #setCharset(Charset)} 指定输出编码</li>
 *   <li>支持通过 {@link #setWorkDirectory(File)} 指定工作目录</li>
 *   <li>支持实时逐行输出（Windows 下优先 ConPTY，失败回退 ProcessBuilder）</li>
 *   <li>支持会话式执行：启动与等待分离、实时输出推送、按会话关闭</li>
 * </ul>
 *
 * <h3>使用示例：</h3>
 * <pre>{@code
 * CmdExecutor executor = new ProcessCmdExecutor();
 * CmdResult result = executor.execute("echo Hello World");
 * System.out.println(result.getStdout());  // "Hello World"
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@SpiDefault
@Spi("process")
public class ProcessCmdExecutor implements CmdExecutor {

    /**
     * 默认的异步执行线程池核心线程数
     */
    private static final int DEFAULT_CORE_POOL_SIZE = 4;

    /**
     * 默认的异步执行线程池最大线程数
     */
    private static final int DEFAULT_MAX_POOL_SIZE = 8;

    /**
     * 默认的异步执行线程池空闲线程存活时间（秒）
     */
    private static final long DEFAULT_KEEP_ALIVE_SECONDS = 60L;

    /**
     * 关闭线程池时的等待时间（秒）
     */
    private static final long SHUTDOWN_WAIT_SECONDS = 5L;

    /**
     * 超时阈值：小于等于该值视为不超时
     */
    private static final long NO_TIMEOUT = 0L;

    /**
     * 初始退出码占位值
     */
    private static final int INITIAL_EXIT_CODE = -1;

    /**
     * 执行器 SPI 名称
     */
    private static final String EXECUTOR_NAME = "process";

    /**
     * 异步执行线程池线程名前缀
     */
    private static final String THREAD_NAME_PREFIX = "cmd-executor-";

    /**
     * 命令非空校验失败的异常消息
     */
    private static final String ERR_INVALID_COMMAND = "Command must not be null or empty";

    /**
     * 系统属性名：操作系统名称
     */
    private static final String OS_NAME_PROPERTY = "os.name";

    /**
     * 操作系统名称中包含的 Windows 关键字
     */
    private static final String OS_NAME_WIN_KEYWORD = "win";

    /**
     * Windows 命令解释器路径
     */
    private static final String CMD_EXE = "cmd.exe";

    /**
     * cmd.exe 的 /c 参数：执行后退出
     */
    private static final String CMD_C_FLAG = "/c";

    /**
     * Unix Shell 路径
     */
    private static final String SH_PATH = "/bin/sh";

    /**
     * Shell 的 -c 参数：执行命令字符串
     */
    private static final String SH_C_FLAG = "-c";

    /**
     * 实时输出流读取异常时的错误上下文标识
     */
    private static final String STREAM_ERROR_CONTEXT = "stream";

    /**
     * 同步执行路径回放保留的头部行数：取最大值以保持「execute 返回全量输出」的原有语义。
     */
    private static final int EXECUTE_HEAD_LINES = Integer.MAX_VALUE;

    /**
     * 会话超时看门狗线程名
     */
    private static final String SESSION_WATCHDOG_NAME = "cmd-session-watchdog";

    /**
     * 异步执行线程池
     */
    private final ExecutorService executorService;

    /**
     * 会话超时看门狗线程池（守护线程，随执行器关闭）
     */
    private final ScheduledExecutorService sessionScheduler;

    /**
     * 输出编码
     */
    private Charset charset;

    /**
     * 工作目录
     */
    private File workDirectory;

    /**
     * 使用默认配置创建执行器
     */
    public ProcessCmdExecutor() {
        this(Charset.defaultCharset(), null);
    }

    /**
     * 创建执行器并指定输出编码
     *
     * @param charset 命令输出编码
     */
    public ProcessCmdExecutor(Charset charset) {
        this(charset, null);
    }

    /**
     * 创建执行器并指定工作目录和输出编码
     *
     * @param charset       命令输出编码
     * @param workDirectory 工作目录
     */
    public ProcessCmdExecutor(Charset charset, File workDirectory) {
        this.charset = charset != null ? charset : Charset.defaultCharset();
        this.workDirectory = workDirectory;
        this.executorService = new ThreadPoolExecutor(
                DEFAULT_CORE_POOL_SIZE,
                DEFAULT_MAX_POOL_SIZE,
                DEFAULT_KEEP_ALIVE_SECONDS,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                ThreadUtils.newDaemonThreadFactory(THREAD_NAME_PREFIX),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        this.sessionScheduler = ThreadUtils.newDaemonSingleThreadScheduledExecutor(SESSION_WATCHDOG_NAME);
    }

    /**
     * 设置输出编码
     *
     * @param charset 编码
     */
    public void setCharset(Charset charset) {
        this.charset = charset != null ? charset : Charset.defaultCharset();
    }

    /**
     * 设置工作目录
     *
     * @param workDirectory 工作目录
     */
    public void setWorkDirectory(File workDirectory) {
        this.workDirectory = workDirectory;
    }

    /**
     * 获取Name
     */
    @Override
    public String getName() {
        return EXECUTOR_NAME;
    }

    // ==================== 会话执行 ====================

    /**
     * 本实现支持会话式执行。
     *
     * @return {@code true}
     */
    @Override
    public boolean supportsSession() {
        return true;
    }

    /**
     * 本实现会跟踪并终止整棵进程树。
     *
     * @return {@code true}
     */
    @Override
    public boolean supportsTreeTermination() {
        return true;
    }

    /**
     * 以会话方式启动数组形式的命令。
     *
     * <p>数组形式直接对应进程参数列表，不经 Shell 解析，语义与
     * {@link #execute(String[])} 一致。启动后的会话登记到 {@link CmdSessions}，
     * 超过空闲 TTL 或数量上限时由注册表淘汰。</p>
     *
     * @param command 程序名与参数数组
     * @param options 启动参数，{@code null} 表示使用默认参数
     * @return 已启动的会话
     */
    @Override
    public CmdSession open(String[] command, CmdOptions options) {
        CmdOptions resolved = resolveOptions(options);
        if (command == null || command.length == 0) {
            return CmdSessions.instance().register(ProcessCmdSession.failed(
                    joinCommand(command), resolved, new IllegalArgumentException(ERR_INVALID_COMMAND)));
        }
        return CmdSessions.instance().register(
                ProcessCmdSession.launch(joinCommand(command), command, resolved, false, sessionScheduler));
    }

    /**
     * 以会话方式启动字符串形式的命令。
     *
     * <p>命令字符串按本实现的既有规则解析（Windows 走 {@code cmd.exe /c}，Unix 走
     * {@code /bin/sh -c}），与 {@link #execute(String)} 完全一致。</p>
     *
     * @param command 命令字符串
     * @param options 启动参数，{@code null} 表示使用默认参数
     * @return 已启动的会话
     */
    @Override
    public CmdSession open(String command, CmdOptions options) {
        CmdOptions resolved = resolveOptions(options);
        if (StringUtils.isNullOrEmpty(command)) {
            return CmdSessions.instance().register(ProcessCmdSession.failed(
                    command, resolved, new IllegalArgumentException(ERR_INVALID_COMMAND)));
        }
        return CmdSessions.instance().register(
                ProcessCmdSession.launch(command, parseCommand(command), resolved, false, sessionScheduler));
    }

    /**
     * 以会话方式启动数组形式的命令，并在进程创建前登记监听器。
     *
     * <p>监听器随会话构造注册，能看到进程的第一行输出；这是原生 CLI 解析 JSON 事件流
     * 的必要条件，避免首行（会话标识/初始化事件）落在注册窗口之外。</p>
     *
     * @param command  程序名与参数数组
     * @param options  启动参数，{@code null} 表示使用默认参数
     * @param listener 输出监听器，可为 {@code null}
     * @return 已启动的会话
     */
    @Override
    public CmdSession open(String[] command, CmdOptions options, Consumer<CmdOutputLine> listener) {
        CmdOptions resolved = resolveOptions(options);
        if (command == null || command.length == 0) {
            return CmdSessions.instance().register(ProcessCmdSession.failed(
                    joinCommand(command), resolved, new IllegalArgumentException(ERR_INVALID_COMMAND)));
        }
        return CmdSessions.instance().register(ProcessCmdSession.launch(
                joinCommand(command), command, resolved, false, sessionScheduler, listener));
    }

    /**
     * 以会话方式启动字符串形式的命令，并在进程创建前登记监听器。
     *
     * @param command  命令字符串
     * @param options  启动参数，{@code null} 表示使用默认参数
     * @param listener 输出监听器，可为 {@code null}
     * @return 已启动的会话
     */
    @Override
    public CmdSession open(String command, CmdOptions options, Consumer<CmdOutputLine> listener) {
        CmdOptions resolved = resolveOptions(options);
        if (StringUtils.isNullOrEmpty(command)) {
            return CmdSessions.instance().register(ProcessCmdSession.failed(
                    command, resolved, new IllegalArgumentException(ERR_INVALID_COMMAND)));
        }
        return CmdSessions.instance().register(ProcessCmdSession.launch(
                command, parseCommand(command), resolved, false, sessionScheduler, listener));
    }

    /**
     * 解析启动参数：补齐实例级工作目录与输出编码。
     *
     * <p>工作目录按「请求级优先、实例级兜底」处理；编码未显式指定（仍为平台默认）时
     * 沿用执行器配置的编码。</p>
     *
     * @param options 调用方参数，可为 {@code null}
     * @return 补齐后的参数
     */
    private CmdOptions resolveOptions(CmdOptions options) {
        CmdOptions resolved = options != null ? options : CmdOptions.none();
        if (resolved.workingDirectory() == null && workDirectory != null) {
            resolved = resolved.withWorkingDirectory(workDirectory);
        }
        if (charset != null && resolved.charset().equals(Charset.defaultCharset())) {
            resolved = resolved.withCharset(charset);
        }
        return resolved;
    }

    // ==================== 同步执行 ====================

    /**
     * 执行（等价于会话路径的启动 + 等待，见 {@link #open(String, CmdOptions)}）
     */
    @Override
    public CmdResult execute(String command) {
        return doExecute(command, NO_TIMEOUT, null);
    }

    /**
     * 执行
     */
    @Override
    public CmdResult execute(String command, long timeout, TimeUnit unit) {
        return doExecute(command, timeout, unit);
    }

    /**
     * 执行
     */
    @Override
    public CmdResult execute(String[] command) {
        return doExecuteArray(command, NO_TIMEOUT, null);
    }

    /**
     * 执行
     */
    @Override
    public CmdResult execute(String[] command, long timeout, TimeUnit unit) {
        return doExecuteArray(command, timeout, unit);
    }

    /**
     * 执行（扩展参数：工作目录/环境变量/标准输入）
     */
    @Override
    public CmdResult execute(String[] command, long timeout, TimeUnit unit,
                             File workingDirectory, Map<String, String> environment, String input) {
        if (command == null || command.length == 0) {
            return errorResult(joinCommand(command), System.currentTimeMillis(),
                    new IllegalArgumentException(ERR_INVALID_COMMAND));
        }
        CmdOptions options = buildExecuteOptions(timeout, unit)
                .withWorkingDirectory(workingDirectory)
                .withEnvironment(environment)
                .withStdin(input);
        return executeSession(command, joinCommand(command), options);
    }

    /**
     * 执行WithOutput（扩展参数）
     */
    @Override
    public CmdResult executeWithOutput(String[] command, long timeout, TimeUnit unit, LineCallback callback,
                                       File workingDirectory, Map<String, String> environment, String input) {
        long startTime = System.currentTimeMillis();
        return executeWithOutputInternal(command, joinCommand(command), timeout, unit, callback, startTime,
                workingDirectory, environment, input);
    }

    /**
     * 执行Async（扩展参数）
     */
    @Override
    public void executeAsync(String[] command, long timeout, TimeUnit unit, CmdCallback callback,
                             File workingDirectory, Map<String, String> environment, String input) {
        String displayCommand = joinCommand(command);
        submitAsync(displayCommand, timeout, unit, callback,
                () -> execute(command, timeout, unit, workingDirectory, environment, input));
    }

    /**
     * 字符串形式的执行入口：解析命令后走会话路径，与 {@link #execute(String)} 共用同一条执行链。
     *
     * @param command 命令字符串
     * @param timeout 超时值（≤0 表示不超时）
     * @param unit    超时单位
     * @return 执行结果
     */
    private CmdResult doExecute(String command, long timeout, TimeUnit unit) {
        long startTime = System.currentTimeMillis();

        if (StringUtils.isNullOrEmpty(command)) {
            return errorResult(command, startTime, new IllegalArgumentException(ERR_INVALID_COMMAND));
        }
        return executeSession(parseCommand(command), command, buildExecuteOptions(timeout, unit));
    }

    /**
     * 数组形式的执行入口：跳过命令字符串解析，直接把参数交给 {@link ProcessBuilder}。
     *
     * @param command 程序名与参数数组
     * @param timeout 超时值（≤0 表示不超时）
     * @param unit    超时单位
     * @return 执行结果
     */
    private CmdResult doExecuteArray(String[] command, long timeout, TimeUnit unit) {
        if (command == null || command.length == 0) {
            return errorResult(joinCommand(command), System.currentTimeMillis(),
                    new IllegalArgumentException(ERR_INVALID_COMMAND));
        }
        return executeSession(command, joinCommand(command), buildExecuteOptions(timeout, unit));
    }

    /**
     * 同步执行的公共实现：启动一个不登记到注册表的内部会话并等待其结束。
     *
     * <p>与会话路径共用同一条启动/读取/关闭链路，区别只在于同步执行需要全量输出，
     * 因此回放缓冲的头部上限取 {@link #EXECUTE_HEAD_LINES}。</p>
     *
     * @param cmdArray       已解析好的参数数组
     * @param displayCommand 用于结果展示的命令字符串
     * @param options        启动参数
     * @return 执行结果
     */
    private CmdResult executeSession(String[] cmdArray, String displayCommand, CmdOptions options) {
        CmdSession session = ProcessCmdSession.launch(displayCommand, cmdArray,
                resolveOptions(options), true, sessionScheduler);
        return awaitSession(session);
    }

    /**
     * 等待会话进入终态并返回结果；中断按失败结果处理，与原同步执行语义一致。
     *
     * @param session 会话
     * @return 执行结果
     */
    private static CmdResult awaitSession(CmdSession session) {
        try {
            return session.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            session.close();
            return errorResult(session.command(), session.startTimeMillis(), e);
        }
    }

    /**
     * 构建同步执行的启动参数：超时可选，回放头部上限保持全量语义。
     *
     * @param timeout 超时值（≤0 表示不超时）
     * @param unit    超时单位
     * @return 启动参数
     */
    private static CmdOptions buildExecuteOptions(long timeout, TimeUnit unit) {
        CmdOptions options = timeout > NO_TIMEOUT && unit != null
                ? CmdOptions.timeout(timeout, unit) : CmdOptions.none();
        return options.withOutputLimits(EXECUTE_HEAD_LINES, CmdOptions.DEFAULT_TAIL_LINES);
    }

    /**
     * 构建执行异常的结果对象。
     *
     * @param command   命令字符串
     * @param startTime 起始时间戳
     * @param throwable 异常对象
     * @return 错误结果
     */
    private static CmdResult errorResult(String command, long startTime, Throwable throwable) {
        return CmdResult.builder()
                .exitCode(CmdResult.EXIT_CODE_ERROR)
                .command(command)
                .startTime(startTime)
                .endTime(System.currentTimeMillis())
                .throwable(throwable)
                .build();
    }

    /**
     * 将参数数组的命令名替换为当前平台可直接启动的形式，仅 Windows 下批处理外壳会触发替换。
     *
     * @param command 参数数组
     * @return 可启动的参数数组，无需替换时返回原数组
     */
    private static String[] launchable(String[] command) {
        if (command == null || command.length == 0 || command[0] == null) {
            return command;
        }
        String program = ExecutableLocator.resolveProgram(command[0]);
        if (program.equals(command[0])) {
            return command;
        }
        String[] copy = command.clone();
        copy[0] = program;
        return copy;
    }

    /**
     * 将参数数组拼接为命令字符串，仅用于结果展示与日志。
     *
     * @param command 参数数组
     * @return 拼接后的命令字符串
     */
    private static String joinCommand(String[] command) {
        if (command == null || command.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String arg : command) {
            if (arg == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(arg);
        }
        return sb.toString();
    }

    // ==================== 异步执行 ====================

    /**
     * 执行Async
     */
    @Override
    public void executeAsync(String command, CmdCallback callback) {
        doExecuteAsync(command, NO_TIMEOUT, null, callback);
    }

    /**
     * 执行Async
     */
    @Override
    public void executeAsync(String command, long timeout, TimeUnit unit, CmdCallback callback) {
        doExecuteAsync(command, timeout, unit, callback);
    }

    /**
     * 执行Async
     */
    @Override
    public void executeAsync(String[] command, CmdCallback callback) {
        doExecuteArrayAsync(command, NO_TIMEOUT, null, callback);
    }

    /**
     * 执行Async
     */
    @Override
    public void executeAsync(String[] command, long timeout, TimeUnit unit, CmdCallback callback) {
        doExecuteArrayAsync(command, timeout, unit, callback);
    }

    /**
     * 异步执行逻辑
     *
     * @param command  待执行命令
     * @param timeout  超时值（≤0 表示不超时）
     * @param unit     超时单位
     * @param callback 执行回调，允许为空
     */
    private void doExecuteAsync(String command, long timeout, TimeUnit unit, CmdCallback callback) {
        submitAsync(command, timeout, unit, callback, () -> doExecute(command, timeout, unit));
    }

    /**
     * 数组形式的异步执行入口：跳过命令字符串解析。
     *
     * @param command  程序名与参数数组
     * @param timeout  超时值（≤0 表示不超时）
     * @param unit     超时单位
     * @param callback 执行回调，允许为空
     */
    private void doExecuteArrayAsync(String[] command, long timeout, TimeUnit unit, CmdCallback callback) {
        String displayCommand = joinCommand(command);
        submitAsync(displayCommand, timeout, unit, callback, () -> doExecuteArray(command, timeout, unit));
    }

    /**
     * 提交异步执行任务的公共逻辑，字符串与数组两种入口共用。
     *
     * @param displayCommand 用于回调通知的命令字符串
     * @param timeout        超时值（≤0 表示不超时）
     * @param unit           超时单位
     * @param callback       执行回调，允许为空
     * @param task           实际执行动作
     */
    private void submitAsync(String displayCommand, long timeout, TimeUnit unit,
                             CmdCallback callback, Supplier<CmdResult> task) {
        CmdCallback finalCallback = callback != null ? callback : new CmdCallback() {
            /**
             * OnComplete
             */
            @Override
            public void onComplete(CmdResult result) {
                // 空操作：未指定回调时静默完成
            }
        };

        executorService.submit(() -> {
            try {
                finalCallback.onStart(displayCommand);
                CmdResult result = task.get();
                if (result.isTimeout()) {
                    finalCallback.onTimeout(displayCommand, timeout, unit);
                }
                finalCallback.onComplete(result);
            } catch (Throwable t) {
                finalCallback.onError(displayCommand, t);
            }
        });
    }

    // ==================== 实时输出执行 ====================

    /**
     * 执行WithOutput
     */
    @Override
    public CmdResult executeWithOutput(String command, long timeout, TimeUnit unit, LineCallback callback) {
        long startTime = System.currentTimeMillis();

        if (StringUtils.isNullOrEmpty(command)) {
            return invalidCommandResult(command, startTime, callback);
        }
        return executeWithOutputInternal(parseCommand(command), command, timeout, unit, callback, startTime);
    }

    /**
     * 执行WithOutput
     */
    @Override
    public CmdResult executeWithOutput(String[] command, long timeout, TimeUnit unit, LineCallback callback) {
        long startTime = System.currentTimeMillis();

        if (command == null || command.length == 0) {
            return invalidCommandResult(joinCommand(command), startTime, callback);
        }
        return executeWithOutputInternal(command, joinCommand(command), timeout, unit, callback, startTime);
    }

    /**
     * 构建空命令的失败结果并通知回调。
     *
     * @param command   命令字符串
     * @param startTime 起始时间戳
     * @param callback  逐行回调
     * @return 错误结果
     */
    private static CmdResult invalidCommandResult(String command, long startTime, LineCallback callback) {
        CmdResult result = errorResult(command, startTime, new IllegalArgumentException(ERR_INVALID_COMMAND));
        callback.onError(command, result.getThrowable());
        return result;
    }

    /**
     * 实时输出执行的主体逻辑，字符串与数组两种入口共用。
     *
     * @param cmdArray       已解析好的参数数组
     * @param displayCommand 用于结果展示与回调通知的命令字符串
     * @param timeout        超时值（≤0 表示不超时）
     * @param unit           超时单位
     * @param callback       逐行回调
     * @param startTime      起始时间戳
     * @return 执行结果
     */
    private CmdResult executeWithOutputInternal(String[] cmdArray, String displayCommand,
                                                long timeout, TimeUnit unit,
                                                LineCallback callback, long startTime) {
        try {
            cmdArray = launchable(cmdArray);
            // 优先使用 ConPTY（Windows 10 1809+ 支持进度条与 ANSI 转义）
            if (WindowsConPtyProcess.isAvailable() && WindowsConPtyProcess.isWindows()) {
                return doExecuteWithOutputConPty(cmdArray, displayCommand, workDirectory,
                        charset, timeout, unit, callback, startTime);
            }

            // 回退到标准 ProcessBuilder
            ProcessBuilder pb = new ProcessBuilder(cmdArray);
            if (workDirectory != null) {
                pb.directory(workDirectory);
            }
            pb.redirectErrorStream(true);

            Process process = pb.start();

            var outputGobbler = new LineStreamGobbler(process.getInputStream(), charset, callback);
            outputGobbler.start();

            boolean timedOut = false;
            if (timeout > NO_TIMEOUT && unit != null) {
                // 带超时等待进程结束
                timedOut = !process.waitFor(timeout, unit);
                if (timedOut) {
                    process.destroyForcibly();
                }
            } else {
                // 无限等待进程结束
                process.waitFor();
            }

            outputGobbler.join();

            long endTime = System.currentTimeMillis();
            int exitCode = timedOut ? CmdResult.EXIT_CODE_TIMEOUT : process.exitValue();

            CmdResult result = CmdResult.builder()
                    .exitCode(exitCode)
                    .stdout(outputGobbler.getContent())
                    .command(displayCommand)
                    .startTime(startTime)
                    .endTime(endTime)
                    .timeout(timedOut)
                    .build();

            callback.onComplete(exitCode);
            return result;

        } catch (Exception e) {
            CmdResult result = errorResult(displayCommand, startTime, e);
            callback.onError(displayCommand, e);
            return result;
        }
    }

    /**
     * 实时输出执行（扩展参数版本）。
     *
     * <p>指定工作目录、环境变量或标准输入时直接走标准 {@link ProcessBuilder}，
     * 不启用 ConPTY（其封装不支持扩展参数的透传）。</p>
     */
    private CmdResult executeWithOutputInternal(String[] cmdArray, String displayCommand,
                                                long timeout, TimeUnit unit,
                                                LineCallback callback, long startTime,
                                                File workingDirectory, Map<String, String> environment,
                                                String input) {
        try {
            ProcessBuilder pb = new ProcessBuilder(launchable(cmdArray));
            if (workingDirectory != null) {
                pb.directory(workingDirectory);
            } else if (workDirectory != null) {
                pb.directory(workDirectory);
            }
            if (CollectionUtils.isNotEmpty(environment)) {
                pb.environment().putAll(environment);
            }
            pb.redirectErrorStream(true);

            Process process = pb.start();

            if (input != null) {
                try (OutputStream os = process.getOutputStream()) {
                    os.write(input.getBytes(charset));
                } catch (IOException ignored) {
                    // 进程可能已提前退出，忽略写输入异常
                }
            }

            var outputGobbler = new LineStreamGobbler(process.getInputStream(), charset, callback);
            outputGobbler.start();

            boolean timedOut = false;
            if (timeout > NO_TIMEOUT && unit != null) {
                timedOut = !process.waitFor(timeout, unit);
                if (timedOut) {
                    process.destroyForcibly();
                }
            } else {
                process.waitFor();
            }

            outputGobbler.join();

            long endTime = System.currentTimeMillis();
            int exitCode = timedOut ? CmdResult.EXIT_CODE_TIMEOUT : process.exitValue();

            CmdResult result = CmdResult.builder()
                    .exitCode(exitCode)
                    .stdout(outputGobbler.getContent())
                    .command(displayCommand)
                    .startTime(startTime)
                    .endTime(endTime)
                    .timeout(timedOut)
                    .build();

            callback.onComplete(exitCode);
            return result;

        } catch (Exception e) {
            CmdResult result = errorResult(displayCommand, startTime, e);
            callback.onError(displayCommand, e);
            return result;
        }
    }

    // ==================== ConPTY 执行 ====================

    /**
     * 使用 Windows ConPTY 执行命令，支持进度条与 ANSI 转义序列
     *
     * @param cmdArray   命令参数数组
     * @param command    原始命令字符串
     * @param workDir    工作目录
     * @param charset    输出编码
     * @param timeout    超时值（≤0 表示不超时）
     * @param unit       超时单位
     * @param callback   逐行回调
     * @param startTime  起始时间戳
     * @return 执行结果
     */
    private CmdResult doExecuteWithOutputConPty(
            String[] cmdArray, String command, File workDir,
            Charset charset, long timeout, TimeUnit unit,
            LineCallback callback, long startTime) {

        try {
            String workDirStr = (workDir != null) ? workDir.getAbsolutePath() : null;
            WindowsConPtyProcess conPty = WindowsConPtyProcess.start(cmdArray, workDirStr);

            var outputGobbler = new LineStreamGobbler(
                    conPty.getInputStream(), charset, callback);
            outputGobbler.start();

            boolean timedOut = false;
            int exitCode = INITIAL_EXIT_CODE;
            try {
                if (timeout > NO_TIMEOUT && unit != null) {
                    long timeoutMs = unit.toMillis(timeout);
                    timedOut = !conPty.waitFor(timeoutMs);
                }
                if (!timedOut) {
                    exitCode = conPty.waitFor();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                timedOut = false;
                conPty.close();
                CmdResult result = CmdResult.builder()
                        .exitCode(CmdResult.EXIT_CODE_ERROR)
                        .command(command)
                        .startTime(startTime)
                        .endTime(System.currentTimeMillis())
                        .throwable(e)
                        .build();
                callback.onError(command, e);
                return result;
            } finally {
                outputGobbler.join();
                conPty.close();
            }

            if (timedOut) {
                exitCode = CmdResult.EXIT_CODE_TIMEOUT;
            }

            long endTime = System.currentTimeMillis();
            CmdResult result = CmdResult.builder()
                    .exitCode(exitCode)
                    .stdout(outputGobbler.getContent())
                    .command(command)
                    .startTime(startTime)
                    .endTime(endTime)
                    .timeout(timedOut)
                    .build();

            callback.onComplete(exitCode);
            return result;

        } catch (Exception e) {
            // ConPTY 启动失败时回调错误并返回错误结果
            CmdResult result = CmdResult.builder()
                    .exitCode(CmdResult.EXIT_CODE_ERROR)
                    .command(command)
                    .startTime(startTime)
                    .endTime(System.currentTimeMillis())
                    .throwable(e)
                    .build();
            callback.onError(command, e);
            return result;
        }
    }

    // ==================== 资源释放 ====================

    /**
     * 关闭
     */
    @Override
    public void close() throws Exception {
        sessionScheduler.shutdownNow();
        executorService.shutdown();
        try {
            if (!executorService.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                executorService.shutdownNow();
            }
        } catch (InterruptedException e) {
            executorService.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    // ==================== 工具方法 ====================

    /**
     * 解析命令字符串为字符串数组
     *
     * <p>在 Windows 上使用 {@code cmd.exe /c}，在 Unix 上使用 {@code /bin/sh -c}。</p>
     *
     * @param command 命令字符串
     * @return 命令参数数组
     */
    static String[] parseCommand(String command) {
        if (StringUtils.isNullOrEmpty(command)) {
            return new String[0];
        }

        String osName = System.getProperty(OS_NAME_PROPERTY, "").toLowerCase();
        if (osName.contains(OS_NAME_WIN_KEYWORD)) {
            return new String[]{CMD_EXE, CMD_C_FLAG, command};
        } else {
            return new String[]{SH_PATH, SH_C_FLAG, command};
        }
    }

    /**
     * 流读取线程，用于异步读取进程的标准输出或错误输出
     */
    static class StreamGobbler extends Thread {
        /**
         * 待读取的输入流
         */
        private final InputStream inputStream;

        /**
         * 输出字符集
         */
        private final Charset charset;

        /**
         * 已读取并拼接的完整内容
         */
        private volatile String content;

        /**
         * Stream Gobbler
         * @param charset 字符集
         * @param inputStream 输入流
         * @return 返回值
        */
        StreamGobbler(InputStream inputStream, Charset charset) {
            this.inputStream = inputStream;
            this.charset = charset;
            this.content = "";
            setDaemon(true);
        }

        /**
         * 运行
         */
        @Override
        public void run() {
            try {
                content = IoUtils.asString(inputStream, charset);
            } catch (Exception e) {
                content = "";
            } finally {
                IoUtils.closeQuietly(inputStream);
            }
        }

        String getContent() {
            return content != null ? content : "";
        }
    }

    /**
     * 逐行读取流并回调的线程，用于实时输出场景
     */
    static class LineStreamGobbler extends Thread {
        /**
         * 待读取的输入流
         */
        private final InputStream inputStream;

        /**
         * 输出字符集
         */
        private final Charset charset;

        /**
         * 逐行回调
         */
        private final LineCallback callback;

        /**
         * 已读取并拼接的完整内容
         */
        private final StringBuilder content;

        /**
         * Line Stream Gobbler
         * @param callback 参数
         * @param charset 字符集
         * @param inputStream 输入流
         * @return 返回值
        */
        LineStreamGobbler(InputStream inputStream, Charset charset, LineCallback callback) {
            this.inputStream = inputStream;
            this.charset = charset;
            this.callback = callback;
            this.content = new StringBuilder();
            setDaemon(true);
        }

        /**
         * 运行
         */
        @Override
        public void run() {
            try (InputStreamReader reader = new InputStreamReader(inputStream, charset)) {
                StringBuilder buf = new StringBuilder();
                int cursor = 0;
                int ch;
                while ((ch = reader.read()) != -1) {
                    if (ch == '\r') {
                        cursor = 0;
                    } else if (ch == '\b') {
                        if (cursor > 0) {
                            cursor--;
                        }
                    } else if (ch == '\n') {
                        String line = buf.toString();
                        content.append(line).append('\n');
                        callback.onLine(line);
                        buf.setLength(0);
                        cursor = 0;
                    } else {
                        if (cursor < buf.length()) {
                            buf.setCharAt(cursor, (char) ch);
                        } else {
                            buf.append((char) ch);
                        }
                        cursor++;
                    }
                }
                if (buf.length() > 0) {
                    String line = buf.toString();
                    content.append(line).append('\n');
                    callback.onLine(line);
                }
            } catch (Exception e) {
                callback.onError(STREAM_ERROR_CONTEXT, e);
            } finally {
                IoUtils.closeQuietly(inputStream);
            }
        }

        String getContent() {
            return content.toString();
        }
    }

    // ==================== 会话实现 ====================

    /**
     * 基于 {@link Process} 的会话实现。
     *
     * <p>实现要点：</p>
     * <ul>
     *     <li>直接子进程退出即完成 {@link #completion()}，不等待管道 EOF，孙进程持有写端也不会拖住完成信号。</li>
     *     <li>stdout / stderr 分别由守护线程逐行读取并推送，两路共用递增序号，回放缓冲有界。</li>
     *     <li>超时看门狗到点主动关闭会话，最终状态为 {@link CmdSessionState#TIMED_OUT}。</li>
     *     <li>关闭先正常终止并等待宽限期，再强制终止，返回前保证直接子进程已退出。</li>
     * </ul>
     */
    static final class ProcessCmdSession implements CmdSession {

        /**
         * 关闭时等待正常退出的宽限毫秒数
         */
        private static final long CLOSE_GRACE_MILLIS = 200L;

        /**
         * 关闭与等待结果时留给管道排空的毫秒数
         */
        private static final long DRAIN_WAIT_MILLIS = 2000L;

        /**
         * 会话标识短写长度（用于线程命名）
         */
        private static final int SHORT_ID_LENGTH = 8;

        /**
         * 会话标识
         */
        private final String id = UUID.randomUUID().toString();

        /**
         * 用于展示的命令字符串
         */
        private final String displayCommand;

        /**
         * 启动参数
         */
        private final CmdOptions options;

        /**
         * 标准输出回放缓冲
         */
        private final CmdOutput stdout;

        /**
         * 标准错误回放缓冲
         */
        private final CmdOutput stderr;

        /**
         * 输出行全局序号
         */
        private final AtomicLong sequence = new AtomicLong();

        /**
         * 实时输出监听器
         */
        private final CopyOnWriteArrayList<Consumer<CmdOutputLine>> listeners = new CopyOnWriteArrayList<>();

        /**
         * 终态闩锁
         */
        private final CountDownLatch terminal = new CountDownLatch(1);

        /**
         * 两路管道排空闩锁
         */
        private final CountDownLatch drained = new CountDownLatch(2);

        /**
         * 观察到的后代进程，用于整树终止
         */
        private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();

        /**
         * 直接子进程退出时完成的 future
         */
        private final CompletableFuture<CmdResult> completion = new CompletableFuture<>();

        /**
         * 生命周期互斥锁
         */
        private final Object lifecycleLock = new Object();

        /**
         * 是否保留原始输出（同步执行路径需要全量内容，会话路径只保留有界回放）
         */
        private final boolean captureRaw;

        /**
         * 原始标准输出（仅 {@link #captureRaw} 为 {@code true} 时创建）
         */
        private final StringBuffer rawStdout;

        /**
         * 原始标准错误（仅 {@link #captureRaw} 为 {@code true} 时创建）
         */
        private final StringBuffer rawStderr;

        /**
         * 启动时间戳
         */
        private final long startTimeMillis;

        /**
         * 直接子进程
         */
        private volatile Process process;

        /**
         * 直接子进程号
         */
        private volatile long pid = -1L;

        /**
         * 会话状态
         */
        private volatile CmdSessionState state = CmdSessionState.PENDING;

        /**
         * 结束时间戳
         */
        private volatile long endTimeMillis;

        /**
         * 退出码
         */
        private volatile Integer exitCode;

        /**
         * 启动或执行异常
         */
        private volatile Throwable failure;

        /**
         * 是否因超时而终止
         */
        private volatile boolean timedOut;

        /**
         * 是否已请求超时终止
         */
        private volatile boolean timeoutRequested;

        /**
         * 超时看门狗任务
         */
        private volatile ScheduledFuture<?> timeoutTask;

        /**
         * 创建会话（尚未启动）。
         *
         * @param displayCommand 展示用命令字符串
         * @param options        启动参数
         * @param captureRaw     是否保留原始输出
         */
        private ProcessCmdSession(String displayCommand, CmdOptions options, boolean captureRaw) {
            this.displayCommand = displayCommand;
            this.options = options;
            this.captureRaw = captureRaw;
            this.stdout = new CmdOutput(options.headLines(), options.tailLines());
            this.stderr = new CmdOutput(options.headLines(), options.tailLines());
            this.rawStdout = captureRaw ? new StringBuffer() : null;
            this.rawStderr = captureRaw ? new StringBuffer() : null;
            this.startTimeMillis = System.currentTimeMillis();
        }

        /**
         * 创建启动失败即终态的会话。
         *
         * @param displayCommand 展示用命令字符串
         * @param options        启动参数
         * @param error          失败原因
         * @return 终态会话
         */
        static ProcessCmdSession failed(String displayCommand, CmdOptions options, Throwable error) {
            ProcessCmdSession session = new ProcessCmdSession(displayCommand, options, false);
            session.exitCode = CmdResult.EXIT_CODE_ERROR;
            session.failure = error;
            session.endTimeMillis = session.startTimeMillis;
            session.state = CmdSessionState.CLOSED;
            session.terminal.countDown();
            session.completion.complete(session.buildResult());
            return session;
        }

        /**
         * 启动会话。
         *
         * @param displayCommand 展示用命令字符串
         * @param cmdArray       已解析好的参数数组
         * @param options        启动参数
         * @param captureRaw     是否保留原始输出
         * @param scheduler      超时看门狗线程池
         * @return 已启动或启动失败的会话
         */
        static ProcessCmdSession launch(String displayCommand, String[] cmdArray, CmdOptions options,
                                        boolean captureRaw, ScheduledExecutorService scheduler) {
            return launch(displayCommand, cmdArray, options, captureRaw, scheduler, null);
        }

        /**
         * 启动会话，并在拉起进程前登记输出监听器。
         *
         * @param displayCommand 展示用命令字符串
         * @param cmdArray       已解析好的参数数组
         * @param options        启动参数
         * @param captureRaw     是否保留原始输出
         * @param scheduler      超时看门狗线程池
         * @param listener       启动前登记的监听器，可为 {@code null}
         * @return 已启动或启动失败的会话
         */
        static ProcessCmdSession launch(String displayCommand, String[] cmdArray, CmdOptions options,
                                        boolean captureRaw, ScheduledExecutorService scheduler,
                                        Consumer<CmdOutputLine> listener) {
            ProcessCmdSession session = new ProcessCmdSession(displayCommand, options, captureRaw);
            if (listener != null) {
                session.onOutput(listener);
            }
            session.start(cmdArray, scheduler);
            return session;
        }

        /**
         * 拉起进程并启动读取、等待与超时线程。
         *
         * @param cmdArray  参数数组
         * @param scheduler 超时看门狗线程池
         */
        private void start(String[] cmdArray, ScheduledExecutorService scheduler) {
            try {
                ProcessBuilder builder = new ProcessBuilder(launchable(cmdArray));
                if (options.workingDirectory() != null) {
                    builder.directory(options.workingDirectory());
                }
                if (!options.inheritEnvironment()) {
                    builder.environment().clear();
                }
                if (CollectionUtils.isNotEmpty(options.environment())) {
                    builder.environment().putAll(options.environment());
                }
                builder.redirectErrorStream(false);

                Process started = builder.start();
                this.process = started;
                this.pid = started.pid();
                this.state = CmdSessionState.RUNNING;

                startPump(started.getInputStream(), false);
                startPump(started.getErrorStream(), true);
                startStdinWriter(started);
                startWaiter(started);
                startTreeWatch(started);

                if (options.hasTimeout()) {
                    try {
                        this.timeoutTask = scheduler.schedule(this::onTimeout,
                                options.timeoutMillis(), TimeUnit.MILLISECONDS);
                    } catch (RejectedExecutionException ignored) {
                        // 执行器已关闭时不再安排超时，会话仍可由调用方显式关闭
                    }
                    if (!state.isActive()) {
                        cancelTimeout();
                    }
                }
            } catch (IOException e) {
                this.failure = e;
                this.exitCode = CmdResult.EXIT_CODE_ERROR;
                this.endTimeMillis = System.currentTimeMillis();
                this.state = CmdSessionState.CLOSED;
                this.completion.complete(buildResult());
                this.terminal.countDown();
            }
        }

        /**
         * 启动一路管道读取线程。
         *
         * @param stream 输入流
         * @param stderr 是否为标准错误
         */
        private void startPump(InputStream stream, boolean stderr) {
            String role = stderr ? "stderr" : "stdout";
            SessionStreamPump pump = new SessionStreamPump(this, stream, options.charset(),
                    stderr, stderr ? rawStderr : rawStdout, threadName(role));
            pump.start();
        }

        /**
         * 启动标准输入写入线程；写入完成后关闭输入管道，让子进程读到 EOF。
         *
         * @param started 直接子进程
         */
        private void startStdinWriter(Process started) {
            String input = options.stdin();
            if (input == null) {
                IoUtils.closeQuietly(started.getOutputStream());
                return;
            }
            Thread writer = new Thread(() -> {
                try (OutputStream os = started.getOutputStream()) {
                    os.write(input.getBytes(options.charset()));
                    os.flush();
                } catch (IOException ignored) {
                    // 进程可能已提前退出，忽略写输入异常
                }
            }, threadName("stdin"));
            writer.setDaemon(true);
            writer.start();
        }

        /**
         * 启动后代进程观察线程，记录存活期间出现的孙进程。
         *
         * <p>直接子进程退出后 {@link Process#descendants()} 会返回空集合，因此必须在运行期
         * 持续采样，才能在关闭时清理整棵树。</p>
         *
         * @param started 直接子进程
         */
        private void startTreeWatch(Process started) {
            Thread watcher = new Thread(() -> {
                try {
                    while (state.isActive()) {
                        started.descendants().forEach(descendants::add);
                        Thread.sleep(200L);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, threadName("tree"));
            watcher.setDaemon(true);
            watcher.start();
        }

        /**
         * 启动直接子进程等待线程。
         *
         * @param started 直接子进程
         */
        private void startWaiter(Process started) {
            Thread waiter = new Thread(() -> {
                try {
                    started.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                cancelTimeout();
                if (!state.isActive()) {
                    return;
                }
                finishTerminal(safeExitValue(started));
            }, threadName("wait"));
            waiter.setDaemon(true);
            waiter.start();
        }

        /**
         * 把会话推进到终态并完成 future。
         *
         * @param code 退出码，{@code null} 表示取不到
         */
        private void finishTerminal(Integer code) {
            CmdResult result;
            synchronized (lifecycleLock) {
                if (terminal.getCount() == 0) {
                    return;
                }
                if (code != null) {
                    this.exitCode = code;
                }
                if (this.exitCode == null) {
                    this.exitCode = CmdResult.EXIT_CODE_ERROR;
                }
                this.timedOut = this.timedOut || timeoutRequested;
                this.endTimeMillis = System.currentTimeMillis();
                this.state = this.timedOut ? CmdSessionState.TIMED_OUT : CmdSessionState.CLOSED;
                cancelTimeout();
                result = buildResult();
                terminal.countDown();
            }
            completion.complete(result);
        }

        /**
         * 超时看门狗：到点主动关闭会话。
         */
        private void onTimeout() {
            if (!state.isActive()) {
                return;
            }
            Process current = process;
            if (current != null && !current.isAlive()) {
                return;
            }
            terminate(false, true);
        }

        /**
         * 单行超限时保存无敏感内容的失败原因并停止整棵进程树。
         */
        private void onLineLimit() {
            this.failure = new IOException("Command output exceeded the configured line character limit");
            terminate(false, false);
        }

        /**
         * 终止会话的公共实现。
         *
         * @param graceful     是否先请求正常退出
         * @param dueToTimeout 是否由超时触发
         */
        private void terminate(boolean graceful, boolean dueToTimeout) {
            synchronized (lifecycleLock) {
                if (dueToTimeout) {
                    timeoutRequested = true;
                }
                Process current = process;
                if (terminal.getCount() == 0 && !isAlive() && !hasLiveDescendant()) {
                    return;
                }
                if (state.isActive()) {
                    state = CmdSessionState.CLOSING;
                }
                if (current != null) {
                    current.descendants().forEach(descendants::add);
                }
                killDescendants();
                if (current != null && current.isAlive()) {
                    if (graceful) {
                        current.destroy();
                        try {
                            current.waitFor(CLOSE_GRACE_MILLIS, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    if (current.isAlive()) {
                        current.destroyForcibly();
                    }
                    waitForExit(current);
                }
                awaitDrain();
                finishTerminal(timeoutRequested
                        ? Integer.valueOf(CmdResult.EXIT_CODE_TIMEOUT) : safeExitValue(current));
            }
        }

        /**
         * 等待直接子进程退出，期间忽略中断并在结束后恢复中断标记。
         *
         * <p>{@link Process#waitFor()} 是可中断方法：中断会让它立即抛异常返回，
         * 若直接把异常向上传递，close 可能在没有等到进程退出时就返回，破坏
         * 「close 返回后 isAlive() == false」的契约。这里循环等待到进程真正退出。</p>
         *
         * @param target 直接子进程
         */
        private static void waitForExit(Process target) {
            boolean interrupted = false;
            while (target.isAlive()) {
                try {
                    target.waitFor();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * 清理已跟踪到的后代进程。
         *
         * <p>必须在终止直接子进程之前调用：父进程先退出会改变孙进程的父关系，
         * 之后只能依赖运行期采样到的句柄。</p>
         */
        private void killDescendants() {
            for (ProcessHandle descendant : descendants) {
                if (descendant.isAlive()) {
                    descendant.destroyForcibly();
                }
            }
        }

        /**
         * 是否仍有存活的后代进程。
         *
         * @return 有存活后代返回 {@code true}
         */
        private boolean hasLiveDescendant() {
            for (ProcessHandle descendant : descendants) {
                if (descendant.isAlive()) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 等待两路管道排空，超时放弃（孙进程持有写端时不会无限等待）。
         */
        private void awaitDrain() {
            if (process == null) {
                return;
            }
            try {
                drained.await(DRAIN_WAIT_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /**
         * 取消超时看门狗。
         */
        private void cancelTimeout() {
            ScheduledFuture<?> task = this.timeoutTask;
            if (task != null) {
                task.cancel(false);
                this.timeoutTask = null;
            }
        }

        /**
         * 推送一行输出：写入回放缓冲并通知监听器。
         *
         * @param stderr 是否为标准错误
         * @param text   行内容
         */
        private void emit(boolean stderr, String text) {
            long seq = sequence.incrementAndGet();
            (stderr ? this.stderr : this.stdout).append(text);
            if (listeners.isEmpty()) {
                return;
            }
            CmdOutputLine line = new CmdOutputLine(seq, stderr, text);
            for (Consumer<CmdOutputLine> listener : listeners) {
                try {
                    listener.accept(line);
                } catch (RuntimeException ignored) {
                    // 监听器异常不能打断管道读取
                }
            }
        }

        /**
         * 构建结果快照。
         *
         * @return 结果
         */
        private CmdResult buildResult() {
            return CmdResult.builder()
                    .exitCode(exitCode != null ? exitCode : CmdResult.EXIT_CODE_ERROR)
                    .stdout(stdoutText())
                    .stderr(stderrText())
                    .command(displayCommand)
                    .startTime(startTimeMillis)
                    .endTime(endTimeMillis)
                    .timeout(timedOut)
                    .throwable(failure)
                    .build();
        }

        /**
         * 取标准输出文本：同步执行路径返回原始内容，会话路径返回有界回放。
         *
         * @return 标准输出文本
         */
        private String stdoutText() {
            return rawStdout != null ? rawStdout.toString() : stdout.text();
        }

        /**
         * 取标准错误文本：同步执行路径返回原始内容，会话路径返回有界回放。
         *
         * @return 标准错误文本
         */
        private String stderrText() {
            return rawStderr != null ? rawStderr.toString() : stderr.text();
        }

        /**
         * 生成线程名。
         *
         * @param role 线程角色
         * @return 线程名
         */
        private String threadName(String role) {
            return "cmd-session-" + role + "-" + id.substring(0, SHORT_ID_LENGTH);
        }

        /**
         * 安全读取退出码。
         *
         * @param target 进程，可为 {@code null}
         * @return 退出码；进程仍存活或为空时返回 {@code null}
         */
        private static Integer safeExitValue(Process target) {
            if (target == null) {
                return null;
            }
            try {
                return target.exitValue();
            } catch (IllegalThreadStateException e) {
                return null;
            }
        }

        /**
         * Id
         */
        @Override
        public String id() {
            return id;
        }

        /**
         * Command
         */
        @Override
        public String command() {
            return displayCommand;
        }

        /**
         * Pid
         */
        @Override
        public long pid() {
            return pid;
        }

        /**
         * State
         */
        @Override
        public CmdSessionState state() {
            return state;
        }

        /**
         * IsAlive
         */
        @Override
        public boolean isAlive() {
            Process current = process;
            return current != null && current.isAlive();
        }

        /**
         * TreeAlive
         */
        @Override
        public boolean treeAlive() {
            Process current = process;
            if (current != null && current.isAlive()) {
                current.descendants().forEach(descendants::add);
            }
            for (ProcessHandle descendant : descendants) {
                if (descendant.isAlive()) {
                    return true;
                }
            }
            return current != null && current.isAlive();
        }

        /**
         * ExitCode
         */
        @Override
        public Integer exitCode() {
            return exitCode;
        }

        /**
         * StartTimeMillis
         */
        @Override
        public long startTimeMillis() {
            return startTimeMillis;
        }

        /**
         * EndTimeMillis
         */
        @Override
        public long endTimeMillis() {
            return endTimeMillis;
        }

        /**
         * Stdout
         */
        @Override
        public CmdOutput stdout() {
            return stdout;
        }

        /**
         * Stderr
         */
        @Override
        public CmdOutput stderr() {
            return stderr;
        }

        /**
         * OnOutput
         */
        @Override
        public void onOutput(Consumer<CmdOutputLine> listener) {
            listeners.add(Objects.requireNonNull(listener, "Output listener must not be null"));
        }

        /**
         * Completion
         */
        @Override
        public CompletableFuture<CmdResult> completion() {
            return completion;
        }

        /**
         * Await
         */
        @Override
        public CmdResult await() throws InterruptedException {
            terminal.await();
            if (process != null) {
                drained.await(DRAIN_WAIT_MILLIS, TimeUnit.MILLISECONDS);
            }
            return buildResult();
        }

        /**
         * AwaitTermination
         */
        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
            if (terminal.getCount() == 0) {
                return true;
            }
            return terminal.await(timeout, unit == null ? TimeUnit.MILLISECONDS : unit);
        }

        /**
         * ToResult
         */
        @Override
        public CmdResult toResult() {
            return state.isTerminal() ? buildResult() : null;
        }

        /**
         * 关闭会话（先正常终止，宽限期后强制终止）
         */
        @Override
        public void close() {
            terminate(true, false);
        }

        /**
         * Close
         */
        @Override
        public void close(boolean graceful) {
            terminate(graceful, false);
        }
    }

    /**
     * 会话管道读取线程：逐字符处理回车、退格与换行，按行推送并写入回放缓冲。
     *
     * <p>与 {@link LineStreamGobbler} 的逐字符语义保持一致，区别是 stdout / stderr 两路
     * 分开读取，且不汇总全量内容（同步执行路径需要时由调用方开启原始输出保留）。</p>
     */
    static final class SessionStreamPump extends Thread {

        /**
         * 所属会话
         */
        private final ProcessCmdSession session;

        /**
         * 待读取的输入流
         */
        private final InputStream inputStream;

        /**
         * 输出字符集
         */
        private final Charset charset;

        /**
         * 是否为标准错误
         */
        private final boolean stderr;

        /**
         * 原始输出累积器（可为 {@code null}）
         */
        private final StringBuffer raw;

        /**
         * 构造会话管道读取线程。
         *
         * @param session     所属会话
         * @param inputStream 输入流
         * @param charset     输出字符集
         * @param stderr      是否为标准错误
         * @param raw         原始输出累积器，可为 {@code null}
         * @param name        线程名
         */
        SessionStreamPump(ProcessCmdSession session, InputStream inputStream, Charset charset,
                          boolean stderr, StringBuffer raw, String name) {
            super(name);
            this.session = session;
            this.inputStream = inputStream;
            this.charset = charset;
            this.stderr = stderr;
            this.raw = raw;
            setDaemon(true);
        }

        /**
         * 运行
         */
        @Override
        public void run() {
            try (InputStreamReader reader = new InputStreamReader(inputStream, charset)) {
                StringBuilder buf = new StringBuilder();
                int cursor = 0;
                int ch;
                while ((ch = reader.read()) != -1) {
                    if (ch != '\r' && ch != '\b' && ch != '\n'
                            && cursor >= session.options.maxLineChars()) {
                        session.onLineLimit();
                        return;
                    }
                    if (raw != null) {
                        raw.append((char) ch);
                    }
                    if (ch == '\r') {
                        cursor = 0;
                    } else if (ch == '\b') {
                        if (cursor > 0) {
                            cursor--;
                        }
                    } else if (ch == '\n') {
                        session.emit(stderr, buf.toString());
                        buf.setLength(0);
                        cursor = 0;
                    } else {
                        if (cursor < buf.length()) {
                            buf.setCharAt(cursor, (char) ch);
                        } else {
                            buf.append((char) ch);
                        }
                        cursor++;
                    }
                }
                if (buf.length() > 0) {
                    session.emit(stderr, buf.toString());
                }
            } catch (IOException ignored) {
                // 进程终止时管道关闭属正常路径
            } finally {
                IoUtils.closeQuietly(inputStream);
                session.drained.countDown();
            }
        }
    }
}
