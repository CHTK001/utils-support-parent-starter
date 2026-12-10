package com.chua.datalake.support.cdc.capture;

import com.chua.common.support.spi.annotations.Spi;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Consumer;

/**
 * 被动采集器（Change Data Capture）扩展点。
 *
 * <p><b>为什么单独立一个 SPI，而不是塞进 PolledDirectory</b>：{@code PolledDirectory} 面向
 * 「常驻监听目录/数据源、事件回调通知」的消费场景（FTP/SFTP/syslog 那种），
 * 而同步任务要的是「给一段起点、跑一个窗口、把变更落库、回写位点」的批处理语义。
 * 两者生命周期、位点模型、行像格式都不同，硬套会让双方都变形。这里按真正的使用方
 * 定制契约：<b>实现只负责「读日志 → 归一化成行事件 → 回传位点」，写库与调度留在业务侧</b>。</p>
 *
 * <p><b>新增数据库支持 = 新增一个实现 + 索引一行</b>，业务代码零改动：</p>
 * <pre>
 * META-INF/extensions/com.chua.datalake.support.cdc.capture.CdcCapture
 *   mysql=com.chua.datalake.support.cdc.capture.MysqlCdcCapture
 * </pre>
 *
 * <p>实现约定：{@link #supports} 接收的是<b>数据库产品名</b>
 * （{@code DatabaseMetaData.getDatabaseProductName()} 或台账类型），大小写不敏感；
 * {@link #open} 只建流不启动，{@link CdcCaptureSession#start()} 才真正连接。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi(CdcCapture.SPI_NAME)
public interface CdcCapture {

    /**
     * 扩展点名称。
     */
    String SPI_NAME = "cdc-capture";

    /**
     * 实现名（{@code mysql} / {@code postgresql}），用于日志与排障。
     *
     * @return 实现名
     */
    String name();

    /**
     * 是否接管该数据库产品。
     *
     * @param databaseProduct 数据库产品名或台账类型，大小写不敏感
     * @return 接管返回 true
     */
    boolean supports(String databaseProduct);

    /**
     * 打开一个捕获会话（不启动；由调用方决定何时 {@code start()}）。
     *
     * @param spec 启动参数
     * @return 捕获会话
     * @throws Exception 参数不合法或实现未就绪（如该库捕获实现待接入）
     */
    CdcCaptureSession open(CdcCaptureSpec spec) throws Exception;

    /**
     * 读取当前日志位点（首轮引导用：先记位点再做全量快照，避免快照期间的变更丢失）。
     *
     * <p>返回的字符串必须能原样作为 {@link CdcCaptureSpec#startPosition()} 回传。
     * 不支持的实现返回 {@code null}，调用方据此判断「该库无法做首轮引导」。</p>
     *
     * @param connection 已建立的源库连接
     * @return 位点串；不支持返回 null
     * @throws SQLException 读取失败
     */
    default String readPosition(Connection connection) throws SQLException {
        return null;
    }

    /**
     * 捕获会话：连接、判活、取当前位点、关闭。
     *
     * @author CH
     * @since 4.0.0.51
     */
    interface CdcCaptureSession extends AutoCloseable {

        /**
         * 建立连接并开始投递事件。
         *
         * <p>连接失败必须抛异常（带可读原因），不允许静默返回后什么都不发生。</p>
         *
         * @throws Exception 连接失败
         */
        void start() throws Exception;

        /**
         * 是否仍在运行（真实连接状态，不是「曾经启动过」）。
         *
         * @return 运行中返回 true
         */
        boolean isRunning();

        /**
         * 当前位点（与 {@link CdcCapture#readPosition} 同格式），未连接时返回起点。
         *
         * @return 位点串
         */
        String currentPosition();

        /**
         * 关闭连接并回收监听线程（幂等）。
         */
        @Override
        void close();
    }
}
