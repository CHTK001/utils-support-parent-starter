package com.chua.javacv.support;

import com.chua.common.support.cmd.SystemOperations;
import com.chua.common.support.spi.annotations.Spi;
import org.bytedeco.javacpp.tools.CommandExecutor;
import org.bytedeco.javacpp.tools.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * 基于 JavaCPP {@code CommandExecutor} 的系统操作实现（SPI 名 {@code javacpp}）。
 *
 * <p>执行路径：{@link CommandExecutor#executeCommand(List, File, Map)} → {@code ProcessBuilder} →
 * {@code inheritIO().waitFor()}，由 JavaCPP 保证跨平台参数转义与空参数（Windows 用 {@code ""} 占位）。</p>
 *
 * <p>输出语义：{@code CommandExecutor} 固定走 {@code inheritIO()}，子进程 stdout/stderr 直接
 * 转发到当前进程控制台，因此 {@link Result#stdout()} 与 {@link Result#stderr()} 恒为空串；
 * 需要捕获输出的场景请使用支持 capture 的 {@code SystemOperations} 实现。</p>
 *
 * <p>超时语义：指定 {@link Duration} 时启动一个定时器到点 {@link Thread#interrupt()} 当前执行线程，
 * {@code waitFor()} 随即抛 {@link InterruptedException}。受 {@code inheritIO} 限制，超时只能停止
 * 等待、无法终止子进程；结果以 {@code exitCode = -1} 返回。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(value = "javacpp", order = 100)
public final class JavacppSystemOperations implements SystemOperations {

    /**
     * JavaCPP 官方日志入口；按 {@code -Dorg.bytedeco.javacpp.logger} 选择 System.err 或 slf4j。
     */
    private static final Logger LOGGER = Logger.create(JavacppSystemOperations.class);

    /**
     * 超时标记：内部返回 {@link Integer#MIN_VALUE} 表示因超时中断
     */
    private static final int TIMEOUT_MARK = Integer.MIN_VALUE;

    @Override
    public String name() {
        return "javacpp";
    }

    @Override
    public Result run(List<String> command, Path cwd, Map<String, String> env) {
        return doRun(command, cwd, env, null);
    }

    @Override
    public Result run(List<String> command, Path cwd, Map<String, String> env, Duration timeout) {
        return doRun(command, cwd, env, timeout);
    }

    private Result doRun(List<String> command, Path cwd, Map<String, String> env, Duration timeout) {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        List<String> argv = new ArrayList<>(command);
        File directory = cwd == null ? null : cwd.toFile();
        CommandExecutor executor = new CommandExecutor(LOGGER);
        long started = System.nanoTime();
        int code;
        String stderr;
        try {
            code = executeWithTimeout(executor, argv, directory, env, timeout);
            if (code == TIMEOUT_MARK) {
                code = -1;
                stderr = "命令执行超时（" + timeout + "）；受 inheritIO 限制，子进程可能仍在运行";
            } else {
                stderr = "";
            }
        } catch (IOException e) {
            throw new IllegalStateException("执行命令失败: " + command, e);
        }
        long elapsedNanos = System.nanoTime() - started;
        return new Result(code, "", stderr, Duration.ofNanos(elapsedNanos));
    }

    private static int executeWithTimeout(CommandExecutor executor, List<String> argv, File directory,
                                          Map<String, String> env, Duration timeout)
            throws IOException {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            try {
                return awaitCompletion(executor, argv, directory, env);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("命令执行被中断", e);
            }
        }
        Thread worker = Thread.currentThread();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(new DaemonFactory());
        timer.schedule(worker::interrupt, timeout.toMillis(), TimeUnit.MILLISECONDS);
        try {
            return awaitCompletion(executor, argv, directory, env);
        } catch (InterruptedException e) {
            // 中断由超时定时器触发；清除中断标志，交由调用方按 TIMEOUT 处理
            Thread.interrupted();
            return TIMEOUT_MARK;
        } finally {
            timer.shutdownNow();
        }
    }

    private static int awaitCompletion(CommandExecutor executor, List<String> argv, File directory,
                                       Map<String, String> env) throws IOException, InterruptedException {
        return executor.executeCommand(argv, directory, env);
    }

    /**
     * 守护线程工厂：超时定时器不得阻止 JVM 退出
     */
    private static final class DaemonFactory implements ThreadFactory {

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "javacpp-cmd-timeout");
            t.setDaemon(true);
            return t;
        }
    }
}
