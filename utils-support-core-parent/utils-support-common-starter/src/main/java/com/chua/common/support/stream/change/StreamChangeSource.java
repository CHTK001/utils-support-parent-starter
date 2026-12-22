package com.chua.common.support.stream.change;

import com.chua.common.support.spi.annotations.Spi;

/**
 * 可回放持久化事件流契约。
 *
 * <p>位点必须是底层事件流自己的游标格式；与无历史的 Pub/Sub 事件源分开。</p>
 */
@Spi
public interface StreamChangeSource extends AutoCloseable {

    /** 实现类型。 */
    String type();

    /** 启动消费。重复启动应幂等。 */
    void start(StreamChangeListener listener);

    /** 最近一条成功处理的底层位点；消费组模式在确认后更新。 */
    String currentPosition();

    /** 启动前设置底层位点；空值表示按实现默认策略消费。 */
    void seedPosition(String position);

    /** 是否运行。 */
    boolean isRunning();

    /** 关闭消费并释放连接。 */
    @Override
    void close();
}
