package com.chua.common.support.lang.cmd;

import java.io.File;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 命令执行器 SPI 接口。
 *
 * <p>定义命令执行的标准行为，支持同步执行、带超时执行和异步执行。
 * 不同的实现可以通过 SPI 机制注册，使用 {@link com.chua.common.support.spi.ServiceProvider} 发现。
 *
 * <p>SPI 扩展点：实现类需标注 {@code @Spi("name")} 注解，例如：
 * <pre>{@code
 * &#64;Spi("process")
 * public class ProcessCmdExecutor implements CmdExecutor { ... }
 * }</pre>
 *
 * <p>使用示例：
 * <pre>{@code
 * // 通过 SPI 获取执行器
 * CmdExecutor executor = ServiceProvider.of(CmdExecutor.class)
 *         .getExtension("process");
 *
 * // 同步执行
 * CmdResult result = executor.execute("ls -la");
 *
 * // 带超时执行
 * CmdResult result = executor.execute("sleep 10", 5, TimeUnit.SECONDS);
 *
 * // 异步执行
 * executor.executeAsync("ping 127.0.0.1", new CmdCallback() {
 *     public void onComplete(CmdResult r) { ... }
 * });
 * }</pre>
 *
 * @author CH
 * @since 2026/07/15
 */
public interface CmdExecutor extends AutoCloseable {

    /**
     * 获取执行器名称
     *
     * @return 执行器名称
     */
    String getName();

    /**
     * 同步执行命令，等待执行完成后返回结果。
     *
     * @param command 要执行的命令字符串
     * @return 命令执行结果
     */
    CmdResult execute(String command);

    /**
     * 同步执行命令，指定超时时间。
     *
     * <p>如果命令在指定时间内未执行完成，将强制终止进程并返回超时结果。
     *
     * @param command 要执行的命令字符串
     * @param timeout 超时时间值
     * @param unit    超时时间单位
     * @return 命令执行结果（可能标记为超时）
     */
    CmdResult execute(String command, long timeout, TimeUnit unit);

    /**
     * 异步执行命令，通过回调接收结果。
     *
     * <p>该方法会立即返回，命令在后台执行。执行完成后通过 {@link CmdCallback} 通知结果。
     *
     * @param command  要执行的命令字符串
     * @param callback 结果回调
     */
    void executeAsync(String command, CmdCallback callback);

    /**
     * 异步执行命令（带超时），通过回调接收结果。
     *
     * @param command  要执行的命令字符串
     * @param timeout  超时时间值
     * @param unit     超时时间单位
     * @param callback 结果回调
     */
    void executeAsync(String command, long timeout, TimeUnit unit, CmdCallback callback);

    // ==================== 数组形式执行 ====================

    /**
     * 同步执行数组形式的命令。
     *
     * <p>数组形式直接对应 {@link ProcessBuilder} 的参数列表，{@code command[0]} 为可执行程序，
     * 其余为参数。参数不经 Shell 解析、无需引号转义，因此天然免疫命令注入，
     * 也不会出现空格、引号在 Windows 与 Unix 上的语义差异。</p>
     *
     * <p><strong>凡是程序生成的参数都应使用数组形式</strong>，而非拼成字符串后调用
     * {@link #execute(String)}——后者需要执行器反向解析，属于有损往返。</p>
     *
     * <p>默认实现将数组以空格拼接后委托给 {@link #execute(String)}，
     * 未覆写的实现类行为与字符串执行保持一致。</p>
     *
     * @param command 程序名与参数数组
     * @return 命令执行结果
     */
    default CmdResult execute(String[] command) {
        return execute(joinCommand(command));
    }

    /**
     * 同步执行数组形式的命令，指定超时时间。
     *
     * @param command 程序名与参数数组
     * @param timeout 超时时间值
     * @param unit    超时时间单位
     * @return 命令执行结果（可能标记为超时）
     */
    default CmdResult execute(String[] command, long timeout, TimeUnit unit) {
        return execute(joinCommand(command), timeout, unit);
    }

    /**
     * 异步执行数组形式的命令，通过回调接收结果。
     *
     * @param command  程序名与参数数组
     * @param callback 结果回调
     */
    default void executeAsync(String[] command, CmdCallback callback) {
        executeAsync(joinCommand(command), callback);
    }

    /**
     * 异步执行数组形式的命令（带超时），通过回调接收结果。
     *
     * @param command  程序名与参数数组
     * @param timeout  超时时间值
     * @param unit     超时时间单位
     * @param callback 结果回调
     */
    default void executeAsync(String[] command, long timeout, TimeUnit unit, CmdCallback callback) {
        executeAsync(joinCommand(command), timeout, unit, callback);
    }

    /**
     * 同步执行数组形式的命令并逐行接收输出。
     *
     * @param command  程序名与参数数组
     * @param callback 逐行输出回调
     * @return 命令执行结果
     */
    default CmdResult executeWithOutput(String[] command, LineCallback callback) {
        return executeWithOutput(joinCommand(command), 0, null, callback);
    }

    /**
     * 同步执行数组形式的命令（带超时）并逐行接收输出。
     *
     * @param command  程序名与参数数组
     * @param timeout  超时时间值
     * @param unit     超时时间单位
     * @param callback 逐行输出回调
     * @return 命令执行结果
     */
    default CmdResult executeWithOutput(String[] command, long timeout, TimeUnit unit, LineCallback callback) {
        return executeWithOutput(joinCommand(command), timeout, unit, callback);
    }

    // ==================== 会话执行 ====================

    /**
     * 是否支持会话式执行。
     *
     * <p>会话把「启动」和「等待结束」拆开，允许在命令运行期间取进程号、实时输出与关闭能力。
     * 不支持的实现 {@link #open(String[], CmdOptions)} 会抛
     * {@link UnsupportedOperationException}，调用方应先用本方法判断。</p>
     *
     * @return 支持会话返回 {@code true}
     */
    default boolean supportsSession() {
        return false;
    }

    /**
     * 是否具备整棵进程树的终止能力。
     *
     * <p>不具备该能力的实现只能终止直接子进程，孙进程可能继续存活；此时
     * {@link CmdSession#treeAlive()} 退化为 {@link CmdSession#isAlive()} 的快照，
     * 不能作为「树已清空」的证明。</p>
     *
     * @return 能保证整树终止返回 {@code true}
     */
    default boolean supportsTreeTermination() {
        return false;
    }

    /**
     * 以会话方式启动数组形式的命令。
     *
     * <p>数组形式直接对应进程参数列表，不经 Shell 解析，语义与
     * {@link #execute(String[])} 一致。启动参数在会话生命周期内不可变更。</p>
     *
     * @param command 程序名与参数数组
     * @param options 启动参数，不允许为 {@code null}
     * @return 已启动的会话
     * @throws UnsupportedOperationException 实现不支持会话时
     * @throws IllegalStateException 进程无法启动时
     */
    default CmdSession open(String[] command, CmdOptions options) {
        throw new UnsupportedOperationException(getName() + " does not support session execution");
    }

    /**
     * 以会话方式启动字符串形式的命令。
     *
     * <p>语义与 {@link #execute(String)} 一致：命令字符串需要按实现自身的规则解析为参数列表。
     * 支持会话的实现应让 {@link #execute(String)} 等价于
     * {@code open(command, options).await()}，不允许维护第二条独立的执行路径。</p>
     *
     * @param command 命令字符串
     * @param options 启动参数，不允许为 {@code null}
     * @return 已启动的会话
     * @throws UnsupportedOperationException 实现不支持会话时
     * @throws IllegalStateException 进程无法启动时
     */
    default CmdSession open(String command, CmdOptions options) {
        throw new UnsupportedOperationException(getName() + " does not support session execution");
    }

    /**
     * 以会话方式启动数组形式的命令，并在进程创建前登记输出监听器。
     *
     * <p>与先 {@link #open(String[], CmdOptions)} 再 {@link CmdSession#onOutput(Consumer)}
     * 相比，本方法保证监听器能看到进程的第一行输出。支持会话的实现应覆写此方法，
     * 把监听器随会话一起注册；默认实现退化为「启动后立即注册」，存在极小窗口的
     * 早期输出丢失风险，仅作为兼容兜底。</p>
     *
     * @param command  程序名与参数数组
     * @param options  启动参数，不允许为 {@code null}
     * @param listener 输出监听器，可为 {@code null}
     * @return 已启动的会话
     * @throws UnsupportedOperationException 实现不支持会话时
     * @throws IllegalStateException 进程无法启动时
     */
    default CmdSession open(String[] command, CmdOptions options, Consumer<CmdOutputLine> listener) {
        CmdSession session = open(command, options);
        if (listener != null) {
            session.onOutput(listener);
        }
        return session;
    }

    /**
     * 以会话方式启动字符串形式的命令，并在进程创建前登记输出监听器。
     *
     * <p>语义同 {@link #open(String[], CmdOptions, Consumer)}，命令字符串按实现自身的
     * 规则解析为参数列表。</p>
     *
     * @param command  命令字符串
     * @param options  启动参数，不允许为 {@code null}
     * @param listener 输出监听器，可为 {@code null}
     * @return 已启动的会话
     * @throws UnsupportedOperationException 实现不支持会话时
     * @throws IllegalStateException 进程无法启动时
     */
    default CmdSession open(String command, CmdOptions options, Consumer<CmdOutputLine> listener) {
        CmdSession session = open(command, options);
        if (listener != null) {
            session.onOutput(listener);
        }
        return session;
    }

    // ==================== 扩展参数执行（工作目录/环境变量/标准输入） ====================

    /**
     * 同步执行数组形式的命令，支持工作目录、环境变量与标准输入。
     *
     * <p>默认实现忽略扩展参数并回退到 {@link #execute(String[], long, TimeUnit)}；
     * 需要完整能力的实现类（如 {@code ProcessCmdExecutor}）应覆写此方法。</p>
     *
     * @param command          程序名与参数数组
     * @param timeout          超时值（≤0 表示不超时）
     * @param unit             超时单位
     * @param workingDirectory 工作目录，可为 null 表示使用当前目录
     * @param environment      附加环境变量，可为 null
     * @param input            标准输入内容，可为 null
     * @return 命令执行结果
     */
    default CmdResult execute(String[] command, long timeout, TimeUnit unit,
                              File workingDirectory, Map<String, String> environment, String input) {
        return execute(command, timeout, unit);
    }

    /**
     * 同步执行数组形式的命令并逐行接收输出，支持工作目录、环境变量与标准输入。
     *
     * <p>默认实现忽略扩展参数并回退到
     * {@link #executeWithOutput(String[], long, TimeUnit, LineCallback)}。</p>
     *
     * @param command          程序名与参数数组
     * @param timeout          超时值（≤0 表示不超时）
     * @param unit             超时单位
     * @param callback         逐行输出回调
     * @param workingDirectory 工作目录，可为 null
     * @param environment      附加环境变量，可为 null
     * @param input            标准输入内容，可为 null
     * @return 命令执行结果
     */
    default CmdResult executeWithOutput(String[] command, long timeout, TimeUnit unit, LineCallback callback,
                                        File workingDirectory, Map<String, String> environment, String input) {
        return executeWithOutput(command, timeout, unit, callback);
    }

    /**
     * 异步执行数组形式的命令，支持工作目录、环境变量与标准输入。
     *
     * <p>默认实现忽略扩展参数并回退到
     * {@link #executeAsync(String[], long, TimeUnit, CmdCallback)}。</p>
     *
     * @param command          程序名与参数数组
     * @param timeout          超时值（≤0 表示不超时）
     * @param unit             超时单位
     * @param callback         结果回调
     * @param workingDirectory 工作目录，可为 null
     * @param environment      附加环境变量，可为 null
     * @param input            标准输入内容，可为 null
     */
    default void executeAsync(String[] command, long timeout, TimeUnit unit, CmdCallback callback,
                              File workingDirectory, Map<String, String> environment, String input) {
        executeAsync(command, timeout, unit, callback);
    }

    /**
     * 将参数数组拼接为命令字符串，供未覆写数组方法的实现类兜底。
     *
     * <p>空数组返回空字符串，交由实现类的空命令校验逻辑处理；
     * 数组中的 null 元素会被跳过，避免拼接时抛出空指针异常。</p>
     *
     * @param command 参数数组
     * @return 拼接后的命令字符串
     */
    private static String joinCommand(String[] command) {
        if (command == null || command.length == 0) {
            return "";
        }
        var sb = new StringBuilder();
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

    /**
     * 释放执行器占用的资源。
     *
     * <p>实现类应在此方法中关闭线程池、清理临时文件等。
     */
    @Override
    default void close() throws Exception {
        // 默认无操作，子类按需重写
    }

    /**
     * 同步执行命令并通过回调逐行输出
     *
     * <p>内部以异步方式启动，通过 {@link LineCallback} 实时接收输出行，
     * 最终阻塞等待执行完成并返回完整结果。</p>
     *
     * @param command  要执行的命令字符串
     * @param callback 逐行输出回调
     * @return 命令执行结果
     */
    default CmdResult executeWithOutput(String command, LineCallback callback) {
        return executeWithOutput(command, 0, null, callback);
    }

    /**
     * 同步执行命令（带超时）并通过回调逐行输出
     *
     * @param command  要执行的命令字符串
     * @param timeout  超时时间值
     * @param unit     超时时间单位
     * @param callback 逐行输出回调
     * @return 命令执行结果
     */
    default CmdResult executeWithOutput(String command, long timeout, TimeUnit unit, LineCallback callback) {
        CmdResult[] result = new CmdResult[1];
        var lock = new Object();
        /**
         * Cmd Callback
         * @param CmdCallback( 参数
         * @param command 参数
         * @param timeout 参数
         * @param unit 参数
         * @return 返回值
        */
        executeAsync(command, timeout, unit, new CmdCallback() {
            /**
             * On开始
             */
            @Override
            public void onStart(String cmd) {
                callback.onLine("[start] " + cmd);
            }
            /**
             * OnComplete
             */
            @Override
            public void onComplete(CmdResult r) {
                result[0] = r;
                callback.onComplete(r.getExitCode());
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
            /**
             * On记录错误
             */
            @Override
            public void onError(String cmd, Throwable t) {
                callback.onError(cmd, t);
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
            /**
             * OnTimeout
             */
            @Override
            public void onTimeout(String cmd, long t, TimeUnit u) {
                callback.onLine("[timeout] " + cmd);
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
        });
        synchronized (lock) {
            try {
                lock.wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return result[0];
    }
}
