package com.chua.common.support.lang.cmd;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 一次命令运行的会话句柄。
 *
 * <p>与一次性 {@link CmdExecutor#execute(String)} 相比，会话把「启动」和「等待结束」拆开，
 * 调用方在命令仍在运行时就能拿到进程号、实时输出与关闭能力。契约如下：</p>
 *
 * <ol>
 *     <li>{@link #completion()} 只等直接子进程退出，不等待输出管道排空；
 *     孙进程继承管道写端导致 EOF 不到达时，它仍会按时完成。</li>
 *     <li>{@link #close()} 是同步的：返回后 {@link #isAlive()} 必须为 {@code false}。
 *     是否连带关闭整棵进程树由实现的能力位决定，见 {@link CmdExecutor#supportsTreeTermination()}。</li>
 *     <li>超时到点必须由实现主动关闭会话，并把状态置为 {@link CmdSessionState#TIMED_OUT}，
 *     不允许只把结果标记为超时后继续留着进程。</li>
 *     <li>会话不会自行消失：终态会话由 {@link CmdSessions} 保留一段时间供事后回放，
 *     直到超过空闲 TTL 或被显式移除。</li>
 *     <li>输出以实时推送为主（{@link #onOutput(Consumer)}），{@link #stdout()} /
 *      {@link #stderr()} 只提供有界回放，回放是否完整看 {@link CmdOutput#truncated()}。</li>
 * </ol>
 *
 * <p>所有方法都允许并发调用；{@link #close()} 与超时看门狗可能同时触发，实现必须保证幂等。</p>
 *
 * @author CH
 * @since 2026/11/30
 */
public interface CmdSession extends AutoCloseable {

    /**
     * 获取会话唯一标识。
     *
     * @return 会话标识
     */
    String id();

    /**
     * 获取用于展示的命令字符串。
     *
     * @return 命令字符串
     */
    String command();

    /**
     * 获取直接子进程号。
     *
     * @return 进程号；进程尚未拉起或平台不支持时返回 {@code -1}
     */
    long pid();

    /**
     * 获取当前状态。
     *
     * @return 会话状态
     */
    CmdSessionState state();

    /**
     * 直接子进程是否仍然存活。
     *
     * @return 存活返回 {@code true}
     */
    boolean isAlive();

    /**
     * 整棵进程树是否仍有存活进程（含孙进程）。
     *
     * <p>不具备整树能力的实现只能退化为 {@link #isAlive()}，此时结论是「尽力而为」的快照，
     * 不能作为「树已清空」的证明。调用方应先用
     * {@link CmdExecutor#supportsTreeTermination()} 判断该结论是否可信。</p>
     *
     * @return 树上仍有存活进程返回 {@code true}
     */
    boolean treeAlive();

    /**
     * 获取退出码。
     *
     * @return 退出码；尚未结束时返回 {@code null}
     */
    Integer exitCode();

    /**
     * 获取启动时间戳（毫秒）。
     *
     * @return 启动时间
     */
    long startTimeMillis();

    /**
     * 获取结束时间戳（毫秒）。
     *
     * @return 结束时间；尚未结束时返回 {@code 0}
     */
    long endTimeMillis();

    /**
     * 获取标准输出回放缓冲。
     *
     * @return 标准输出缓冲
     */
    CmdOutput stdout();

    /**
     * 获取标准错误回放缓冲。
     *
     * @return 标准错误缓冲
     */
    CmdOutput stderr();

    /**
     * 注册实时输出监听器。
     *
     * <p>监听器只接收注册之后产生的行，历史内容请从 {@link #stdout()} / {@link #stderr()} 回放。
     * 监听器在读取线程上同步执行，耗时逻辑应自行转交线程池，避免阻塞管道读取。</p>
     *
     * @param listener 行监听器，不允许为 {@code null}
     */
    void onOutput(Consumer<CmdOutputLine> listener);

    /**
     * 直接子进程退出时完成的 future。
     *
     * <p>完成值是该时刻的结果快照，此时输出管道可能仍有未读数据；需要完整结果请改用
     * {@link #await()}。future 不会以异常方式完成：进程启动失败同样以
     * {@link CmdResult#EXIT_CODE_ERROR} 的结果返回。</p>
     *
     * @return 完成 future
     */
    CompletableFuture<CmdResult> completion();

    /**
     * 等待会话进入终态并返回完整结果。
     *
     * @return 执行结果
     * @throws InterruptedException 等待被中断
     */
    CmdResult await() throws InterruptedException;

    /**
     * 在限定时间内等待会话进入终态。
     *
     * <p>返回 {@code false} 只表示「本次没有等到终态」，不代表会话被关闭；
     * 需要终止请显式调用 {@link #close()}。</p>
     *
     * @param timeout 最长等待时间
     * @param unit    时间单位
     * @return 已进入终态返回 {@code true}
     * @throws InterruptedException 等待被中断
     */
    boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException;

    /**
     * 获取当前结果快照。
     *
     * <p>只有终态会话才返回结果；仍在运行时返回 {@code null}，
     * 避免把「还没跑完」误读成执行失败。</p>
     *
     * @return 结果快照，未结束时为 {@code null}
     */
    CmdResult toResult();

    /**
     * 强制关闭会话，返回时保证直接子进程已经退出。
     *
     * <p>实现应先尝试正常终止，短暂等待后升级为强制终止；具备整树能力的实现
     * 必须把整棵树一起关闭。本方法幂等，重复调用不会抛异常。</p>
     */
    @Override
    void close();

    /**
     * 关闭会话，可选择先尝试优雅终止。
     *
     * @param graceful {@code true} 表示先请求正常退出，等待宽限期后再强制终止；
     *                 {@code false} 表示直接强制终止
     */
    void close(boolean graceful);
}
