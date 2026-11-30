package com.chua.common.support.lang.cmd;

import java.io.File;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 命令会话的启动参数。
 *
 * <p>会话与一次性 {@code execute} 的区别在于生命周期由调用方掌握，因此超时、工作目录、
 * 环境变量、标准输入与输出回放上限都必须在启动时一次给定，启动后不再变更。</p>
 *
 * <p>约束：</p>
 * <ul>
 *     <li>{@link #timeoutMillis()} 为 {@code 0} 表示不设超时；超时到点必须由实现主动关闭会话，
 *     而不是只把结果标记为超时。</li>
 *     <li>{@link #environment()} 在 {@link #inheritEnvironment()} 为 {@code true} 时只做
 *     「追加/覆盖」；为 {@code false} 时子进程环境从空白开始，只包含本参数给出的变量。
 *     需要最小权限环境（不泄漏父进程凭据）的调用方应显式关闭继承。</li>
 *     <li>{@link #headLines()} 与 {@link #tailLines()} 只影响事后回放，不影响实时推送。</li>
 * </ul>
 *
 * @param timeoutMillis     超时毫秒数，{@code 0} 表示不超时
 * @param workingDirectory  工作目录，{@code null} 表示使用执行器实例的工作目录或当前目录
 * @param environment       追加或完整的环境变量，不允许为 {@code null}
 * @param stdin             标准输入内容，{@code null} 表示立即关闭标准输入
 * @param charset           输出与输入编码，不允许为 {@code null}
 * @param headLines         回放保留的头部行数
 * @param tailLines         回放保留的尾部行数
 * @param inheritEnvironment 是否继承父进程环境；{@code false} 时只使用 {@link #environment()}
 * @param maxLineChars 单行输出最多保留的字符数；超过时终止进程，防止未换行输出耗尽内存
 * @author CH
 * @since 2026/11/30
 */
public record CmdOptions(long timeoutMillis,
                         File workingDirectory,
                         Map<String, String> environment,
                         String stdin,
                         Charset charset,
                         int headLines,
                         int tailLines,
                         boolean inheritEnvironment,
                         int maxLineChars) {

    /**
     * 默认头部保留行数。
     */
    public static final int DEFAULT_HEAD_LINES = 200;

    /**
     * 默认尾部保留行数。
     */
    public static final int DEFAULT_TAIL_LINES = 2000;

    /** 单行读取上限；调用方可按协议大小显式调节。 */
    public static final int DEFAULT_MAX_LINE_CHARS = 2 * 1024 * 1024;

    /**
     * 兼容原有八参数构造器，使用有界单行读取。
     * @param timeoutMillis 超时毫秒数
     * @param workingDirectory 工作目录
     * @param environment 子进程环境
     * @param stdin 标准输入
     * @param charset 字符集
     * @param headLines 头部回放行数
     * @param tailLines 尾部回放行数
     * @param inheritEnvironment 是否继承环境
     */
    public CmdOptions(long timeoutMillis, File workingDirectory, Map<String, String> environment,
                      String stdin, Charset charset, int headLines, int tailLines, boolean inheritEnvironment) {
        this(timeoutMillis, workingDirectory, environment, stdin, charset, headLines, tailLines,
                inheritEnvironment, DEFAULT_MAX_LINE_CHARS);
    }

    /**
     * 紧凑构造器：统一校验与防御性拷贝。
     */
    public CmdOptions {
        if (timeoutMillis < 0) {
            throw new IllegalArgumentException("Timeout must not be negative");
        }
        if (headLines < 0 || tailLines < 0) {
            throw new IllegalArgumentException("Output limits must not be negative");
        }
        if (maxLineChars < 1) {
            throw new IllegalArgumentException("Line character limit must be positive");
        }
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        charset = charset == null ? Charset.defaultCharset() : charset;
    }

    /**
     * 默认参数：不超时、继承当前目录与环境、按平台默认编码。
     *
     * @return 默认参数
     */
    public static CmdOptions none() {
        return new CmdOptions(0, null, Map.of(), null, Charset.defaultCharset(),
                DEFAULT_HEAD_LINES, DEFAULT_TAIL_LINES, true);
    }

    /**
     * 指定超时的参数。
     *
     * @param timeoutMillis 超时毫秒数，{@code 0} 表示不超时
     * @return 参数
     */
    public static CmdOptions timeout(long timeoutMillis) {
        return none().withTimeout(timeoutMillis);
    }

    /**
     * 指定超时的参数。
     *
     * @param timeout 超时值
     * @param unit    超时单位
     * @return 参数
     */
    public static CmdOptions timeout(long timeout, TimeUnit unit) {
        if (unit == null) {
            throw new IllegalArgumentException("TimeUnit must not be null");
        }
        return timeout(toMillis(timeout, unit));
    }

    /**
     * 复用当前参数并替换超时。
     *
     * @param millis 超时毫秒数，{@code 0} 表示不超时
     * @return 新参数
     */
    public CmdOptions withTimeout(long millis) {
        return new CmdOptions(millis, workingDirectory, environment, stdin, charset, headLines, tailLines,
                inheritEnvironment, maxLineChars);
    }

    /**
     * 复用当前参数并设置工作目录。
     *
     * @param directory 工作目录，{@code null} 表示不指定
     * @return 新参数
     */
    public CmdOptions withWorkingDirectory(File directory) {
        return new CmdOptions(timeoutMillis, directory, environment, stdin, charset, headLines, tailLines,
                inheritEnvironment, maxLineChars);
    }

    /**
     * 复用当前参数并设置追加环境变量。
     *
     * @param env 追加环境变量
     * @return 新参数
     */
    public CmdOptions withEnvironment(Map<String, String> env) {
        return new CmdOptions(timeoutMillis, workingDirectory, env, stdin, charset, headLines, tailLines,
                inheritEnvironment, maxLineChars);
    }

    /**
     * 复用当前参数并设置是否继承父进程环境。
     *
     * <p>{@code false} 时子进程只拿到 {@link #environment()} 给出的变量，适合只注入
     * 最小凭据集合的原生进程，避免父进程凭据被动继承。</p>
     *
     * @param inherit 是否继承父进程环境
     * @return 新参数
     */
    public CmdOptions withEnvironmentInheritance(boolean inherit) {
        return new CmdOptions(timeoutMillis, workingDirectory, environment, stdin, charset, headLines, tailLines,
                inherit, maxLineChars);
    }

    /**
     * 复用当前参数并设置标准输入。
     *
     * @param input 标准输入内容，{@code null} 表示立即关闭标准输入
     * @return 新参数
     */
    public CmdOptions withStdin(String input) {
        return new CmdOptions(timeoutMillis, workingDirectory, environment, input, charset, headLines, tailLines,
                inheritEnvironment, maxLineChars);
    }

    /**
     * 复用当前参数并设置编码。
     *
     * @param value 编码
     * @return 新参数
     */
    public CmdOptions withCharset(Charset value) {
        return new CmdOptions(timeoutMillis, workingDirectory, environment, stdin, value, headLines, tailLines,
                inheritEnvironment, maxLineChars);
    }

    /**
     * 复用当前参数并设置回放上限。
     *
     * @param head 头部保留行数
     * @param tail 尾部保留行数
     * @return 新参数
     */
    public CmdOptions withOutputLimits(int head, int tail) {
        return new CmdOptions(timeoutMillis, workingDirectory, environment, stdin, charset, head, tail,
                inheritEnvironment, maxLineChars);
    }

    /**
     * 设置在追加字符前执行的单行读取上限。
     * @param limit 最大字符数，必须为正数
     * @return 新参数
     */
    public CmdOptions withMaxLineChars(int limit) {
        return new CmdOptions(timeoutMillis, workingDirectory, environment, stdin, charset, headLines, tailLines,
                inheritEnvironment, limit);
    }

    /**
     * 是否设置了超时。
     *
     * @return 设置了超时返回 {@code true}
     */
    public boolean hasTimeout() {
        return timeoutMillis > 0;
    }

    /**
     * 将超时值折算为毫秒，溢出时取 {@link Long#MAX_VALUE}。
     *
     * @param timeout 超时值
     * @param unit    超时单位
     * @return 毫秒数
     */
    private static long toMillis(long timeout, TimeUnit unit) {
        if (timeout <= 0) {
            return 0;
        }
        long millis = unit.toMillis(timeout);
        return millis <= 0 ? 1 : millis;
    }
}
