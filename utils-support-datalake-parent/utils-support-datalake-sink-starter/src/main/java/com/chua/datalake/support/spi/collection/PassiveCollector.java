package com.chua.datalake.support.spi.collection;

import java.util.Map;
import java.util.Set;

/**
 * 被动数据采集器 SPI。
 *
 * <p>与 {@link ActiveCollector} 对称：主动采集器由采集器自身轮询/监听数据源，
 * 被动采集器由数据源推送事件（CDC binlog、MQTT/Kafka 订阅、Webhook 等）。
 * 两者共用同一个数据出口 {@link DataHandler}，最终交付给管线
 * {@code handle(pipelineId, envelope)}。</p>
 *
 * <p>注册方式：实现类标注 {@code @Spi("协议名")} 并在
 * {@code META-INF/extensions/com.chua.datalake.support.spi.collection.PassiveCollector}
 * 追加一行实现类全限定名（支持 {@code 别名=全限定名}）。</p>
 *
 * <p>运行时动态性：通过 OSGi 安装/卸载或 Spring 容器注入的采集器，
 * 由 {@code CollectorManager} 在服务快照变化时调用 {@link #stop()} 并摘除映射。
 * 实现类应保证 {@code stop()} 幂等。</p>
 *
 * <p>映射键 {@code source}：CDC 用 {@code 库.表}（如 {@code order_db.t_order}）；
 * MQTT/Kafka 用 topic（如 {@code sensor/+/data}）。一个采集器实例可绑定多个映射。</p>
 *
 * <p>投递语义由实现方决定并记录在 {@link #getStatus()}：
 * 至少一次（失败不推进位点/断点）或至多一次。实现应在 {@code handle} 抛异常时
 * 保持位点原位，让消费方重启后重投。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see ActiveCollector
 * @see DataHandler
 */
public interface PassiveCollector {

    /**
     * 协议名称（如 {@code MYSQL-BINLOG} / {@code MQTT-V5} / {@code KAFKA}）。
     * <p>用于日志、状态导出与多协议归一；建议与 {@code @Spi} 别名一致，全大写。</p>
     *
     * @return 协议名
     */
    String protocol();

    /**
     * 是否接管该数据库产品。
     *
     * <p>按数据库产品名（{@code DatabaseMetaData.getDatabaseProductName()} 或台账类型）
     * 路由，大小写不敏感；与数据库无关的采集器（MQTT/Kafka/Webhook）返回
     * {@code false} 即可，调用方不会用产品名选它们。</p>
     *
     * @param databaseProduct 数据库产品名，可为空
     * @return 接管返回 true；默认 false（非数据库采集器）
     */
    default boolean supports(String databaseProduct) {
        return false;
    }

    /**
     * 停止前排空：等待已收到的事件全部交给 {@code DataHandler} 处理完。
     *
     * <p>{@link #stop()} 关闭底层连接是异步的，立即返回不代表在途事件已交付；
     * 有界窗口消费（按位点收尾）必须先 {@code drain} 再取位点，否则最后一批
     * 事件会丢。超时后返回 false，调用方自行决定是否继续停止。</p>
     *
     * @param timeoutMillis 等待上限（毫秒）
     * @return true 表示已排空；false 表示超时
     */
    default boolean drain(long timeoutMillis) {
        return true;
    }


    /**
     * 启动采集器。
     * <p>幂等：已启动时直接返回。启动失败应抛出异常，调用方不会误以为已就绪。</p>
     *
     * @throws Exception 启动失败
     */
    void start() throws Exception;

    /**
     * 停止采集器并释放资源。
     * <p>幂等：未启动或已停止时直接返回；关闭阶段异常只记日志。</p>
     */
    void stop();

    /**
     * 是否正在运行。
     * <p>应反映底层连接/订阅的真实状态，而非「已调用过 start」。</p>
     *
     * @return true 表示运行中
     */
    boolean isRunning();

    /**
     * 注入数据处理器。
     * <p>由 {@code CollectorManager} 在启动前调用；实现方不得为 null。</p>
     *
     * @param handler 数据处理器
     */
    void setHandler(DataHandler handler);

    /**
     * 注册源到管线映射。
     * <p>同标识覆盖；{@code source} 或 {@code pipelineId} 为空时忽略。</p>
     *
     * @param source     源标识（表名 / topic / 逻辑路径）
     * @param pipelineId 管线标识
     */
    void registerMapping(String source, String pipelineId);

    /**
     * 注销源映射。
     *
     * @param source 源标识
     */
    void unregisterMapping(String source);

    /**
     * 获取全部源映射（不可变）。
     *
     * @return 源标识 → 管线标识
     */
    Map<String, String> getMappings();

    /**
     * 获取已订阅的源集合（不可变）。
     *
     * @return 源标识集合
     */
    Set<String> subscribedSources();

    /**
     * 获取采集器状态键值对。
     * <p>至少包含 {@code protocol}、{@code running}、{@code mappings}；
     * CDC 建议附 {@code position}（binlog 位点）与 {@code eventCount}。</p>
     *
     * @return 状态
     */
    Map<String, Object> getStatus();
}
