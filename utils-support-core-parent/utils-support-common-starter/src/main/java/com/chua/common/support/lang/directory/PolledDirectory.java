package com.chua.common.support.lang.directory;

import com.chua.common.support.lang.directory.environment.DirectoryPollerEnvironment;
import com.chua.common.support.lang.directory.executor.DirectoryPollerExecutor;
import com.chua.common.support.lang.directory.executor.VirtualThreadPollerExecutor;

/**
 * 可轮询目录接口，定义目录或数据源变更监听的生命周期方法。
 * <p>
 * 适用于无法使用 JDK WatchService 的场景（如 FTP、SFTP、数据库 CDC），
 * 通过定时调用 {@link #upgrade()} 对比快照发现变更。
 * </p>
 *
 * @author CH
 * @since 2024/12/12
 */
public interface PolledDirectory extends AutoCloseable {

    /**
     * 判断当前实现是否委托操作系统监听（如 WatchService）。
     * <p>返回 true 时由事件驱动，返回 false 时使用定时轮询。</p>
     *
     * @return true 表示由操作系统事件驱动，false 表示需要定时轮询
     */
    default boolean isDelegatedOperatingSystem() {
        return false;
    }

    /**
     * 启动目录监听（自动创建执行器）。
     * <p>简化入口，无需手动构造执行器。
     * 事件驱动型（{@link #isDelegatedOperatingSystem()} 返回 true）忽略 executor，
     * 轮询型自动创建 {@link VirtualThreadPollerExecutor}。</p>
     *
     * @param environment 环境配置
     */
    default void start(DirectoryPollerEnvironment environment) {
        if (isDelegatedOperatingSystem()) {
            start(environment, null);
        } else {
            start(environment, new VirtualThreadPollerExecutor(this, environment));
        }
    }

    /**
     * 启动目录监听（自定义执行器）。
     *
     * @param environment 环境配置
     * @param executor    执行器，传入 null 时由实现类自行创建
     */
    void start(DirectoryPollerEnvironment environment, DirectoryPollerExecutor executor);

    /**
     * 当前是否处于运行中。
     *
     * <p>供上层在重复 {@link #start(DirectoryPollerEnvironment, DirectoryPollerExecutor)}
     * 前判活，避免同一数据源上挂起多个轮询循环或多个抓包进程。</p>
     *
     * <p>默认返回 {@code true}：未自行维护运行状态的实现无法感知启动与停止，
     * 一律视为可用，以保持既有实现的行为不变。自行维护状态的实现
     * （如基于 {@code AtomicBoolean} 的轮询型与事件驱动型实现）应覆写本方法。</p>
     *
     * @return 运行中返回 true
     */
    default boolean isRunning() {
        return true;
    }

    /**
     * 当前变更位点。
     *
     * <p>供「有界窗口 + 位点回写」的消费方在停止前读取；连续监听型实现可返回
     * {@code null}。返回格式由实现决定（如 MySQL {@code 文件:位点}、PostgreSQL LSN）。</p>
     *
     * @return 位点串；不提供时返回 null
     */
    default String currentPosition() {
        return null;
    }

    /**
     * 预置续读位点。
     *
     * <p>有界窗口消费在启动前把上次位点传回实现，避免从头重放；连续监听型实现
     * 可忽略。格式与 {@link #currentPosition()} 一致。</p>
     *
     * @param position 位点串；空表示不预置
     */
    default void seedPosition(String position) {
    }

    /**
     * 停止前排空在途事件。
     *
     * <p>停止/关闭底层连接是异步的，立即返回不代表已回调的事件都已交付。
     * 有界窗口消费应先 {@code drain} 再取位点，避免最后一批事件丢失。</p>
     *
     * @param timeoutMillis 等待上限（毫秒）
     * @return true 表示已排空；false 表示超时
     */
    default boolean drain(long timeoutMillis) {
        return true;
    }

    /**
     * 停止目录监听。
     *
     * <p>语义上与 {@link #close()} 等价：停止监听并释放资源。本方法存在的意义是让
     * "停止"这一意图在调用侧读起来明确，且允许支持暂停/恢复的实现单独覆写
     * （例如网卡抓包会话的"暂停"并不等于"关闭"）。</p>
     *
     * <p>默认直接委托 {@link #close()}，已有调用方行为不变。</p>
     */
    default void stop() {
        try {
            close();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            // AutoCloseable#close 声明了受检异常，而本方法不向外抛，
            // 以便调用方无需为此增加 try/catch；此处转为非受检异常而非吞掉
            throw new IllegalStateException("停止轮询目录失败", e);
        }
    }

    /**
     * 执行一次轮询对比，由定时调度器周期性调用。
     * <p>实现类应在此方法中获取最新快照，与缓存对比后通过 {@link PolledListener} 分发事件。</p>
     */
    void upgrade();

    /**
     * 注册事件监听器。
     *
     * @param listener 监听器
     */
    void addListener(PolledListener listener);
}
