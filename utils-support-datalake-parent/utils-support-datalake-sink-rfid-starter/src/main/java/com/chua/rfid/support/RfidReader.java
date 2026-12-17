package com.chua.rfid.support;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.rfid.support.model.RfidLockScope;
import com.chua.rfid.support.model.RfidReadRequest;
import com.chua.rfid.support.model.RfidTag;
import com.chua.rfid.support.model.RfidWriteRequest;

import java.util.List;

/**
 * RFID 读写器门面 SPI。
 *
 * <p>接口只描述读写语义，不绑定频段与传输；具体实现通过
 * {@code META-INF/extensions/com.chua.rfid.support.RfidReader} 以别名注册，
 * 频段差异由 {@link RfidCodec} 实现消化，传输差异由实现类分工（TCP / 串口）。</p>
 *
 * <p>使用方式（由配置的 {@link RfidSetting#getTransport()} 选择实现）：</p>
 * <pre>{@code
 * RfidSetting setting = RfidSetting.of("192.168.1.10", 4001)
 *         .setBand(RfidBand.UHF_EPC_GEN2);
 * try (RfidReader reader = RfidReader.create(setting)) {
 *     reader.connect();
 *     List<RfidTag> tags = reader.inventory(RfidReadRequest.inventoryOnly(null, true));
 * }
 * }</pre>
 *
 * <p>线程安全口径：同一实例的命令串行下发（通道本身单连接/单串口），
 * 多线程并发调用由实现内部串行化或明确拒绝，不静默乱序拼帧。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface RfidReader extends AutoCloseable {

    /**
     * 按配置中的传输方式创建读写器（频段编解码在实现内按配置取，本门面不分频段建实例）。
     *
     * <p>{@link RfidTransport#TCP} 映射到 {@code rfid-tcp}，
     * {@link RfidTransport#SERIAL} 映射到 {@code rfid-serial}。</p>
     *
     * @param setting 读写器配置
     * @return 读写器实例
     * @throws RfidException 配置非法或未找到实现时抛出
     */
    static RfidReader create(RfidSetting setting) {
        if (setting == null) {
            throw new RfidException("RFID 读写器配置不能为空");
        }
        setting.validate();
        RfidReader reader = ServiceProvider.of(RfidReader.class)
                .getNewExtension(setting.getTransport().getSpiType(), setting);
        if (reader == null) {
            throw new RfidException("未找到 RFID 读写器实现: " + setting.getTransport().getSpiType());
        }
        return reader;
    }

    /**
     * 建立连接（TCP 建连 / 串口打开）。
     *
     * @throws RfidException 连接失败时抛出
     */
    void connect();

    /**
     * 判断连接是否可用。
     *
     * @return 已连接返回 {@code true}
     */
    boolean isConnected();

    /**
     * 获取读写器配置。
     *
     * @return 配置实例
     */
    RfidSetting getSetting();

    /**
     * 盘存（清点当前射频场内的标签）。
     *
     * <p>多读合并口径由实现保证：同一标签本轮多次命中合并为一行，
     * {@link RfidTag#readCount()} 为命中次数。</p>
     *
     * @param request 读取请求（频段/天线/TID 附带口径）
     * @return 标签列表（空列表表示本轮无标签，不抛异常）
     * @throws RfidException 通信失败或对端返回错误响应时抛出
     */
    List<RfidTag> inventory(RfidReadRequest request);

    /**
     * 读单个标签的用户区（可选附带 TID）。
     *
     * @param request 读取请求（含目标标签与用户区参数）
     * @return 标签读数（含用户区十六进制文本）
     * @throws RfidException 通信失败、无标签或对端错误时抛出
     */
    RfidTag readTag(RfidReadRequest request);

    /**
     * 写单个标签的用户区。
     *
     * @param request 写入请求
     * @throws RfidException 通信失败、无标签或对端错误时抛出
     */
    void writeTag(RfidWriteRequest request);

    /**
     * 锁定单个标签的存储区（不可逆，调用方须先确认范围）。
     *
     * @param request 写入请求形态（目标标签/天线/口令）与锁定范围
     * @param scope   锁定范围
     * @throws RfidException 通信失败或对端错误时抛出
     */
    void lockTag(RfidWriteRequest request, RfidLockScope scope);

    /**
     * 关闭连接并释放资源。
     */
    @Override
    void close();
}
