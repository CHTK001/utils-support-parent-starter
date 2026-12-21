package com.chua.common.support.storage.change;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 对象存储变更源契约。
 *
 * <p>实现可使用服务端原生事件，也可在能力明确声明为轮询时扫描对象元数据；每个实例对应一个已配置的 bucket/前缀。
 * {@link #start(ObjectChangeListener)} 启动前可调用 {@link #seedPosition(String)} 传入恢复位点；原生流实现可维护位点，
 * 轮询实现返回 null。调用方必须保留 at-least-once 语义并以对象 key/ETag 自行实现幂等。</p>
 */
@Spi
public interface ObjectChangeSource extends AutoCloseable {

    /** 对外稳定的实现名。 */
    String type();

    /** 启动事件接收。重复调用应幂等。 */
    void start(ObjectChangeListener listener);

    /** 当前恢复位点；轮询快照实现可返回 null。 */
    default String currentPosition() {
        return null;
    }

    /** 预置恢复位点；轮询快照实现可忽略。 */
    default void seedPosition(String position) {
    }

    /** 是否正在接收。 */
    boolean isRunning();

    /** 停止并释放该源持有的资源。 */
    @Override
    void close();
}
