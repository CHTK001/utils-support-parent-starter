package com.chua.rfid.support;

import com.chua.rfid.support.model.RfidLockScope;
import com.chua.rfid.support.model.RfidReadRequest;
import com.chua.rfid.support.model.RfidTag;
import com.chua.rfid.support.model.RfidWriteRequest;

import java.util.List;

/**
 * RFID 帧编解码 SPI（按频段注册，与传输通道正交）。
 *
 * <p>TCP 与串口共用同一套编解码：实现只负责「请求对象 → 帧字节」与
 * 「响应帧字节 → 结果对象」，不碰连接与调度。新增频段 = 新增一个实现 +
 * {@code META-INF/extensions/com.chua.rfid.support.RfidCodec} 索引一行。</p>
 *
 * <p>帧界定与校验（长度/CRC/帧头）由实现负责；畸形帧必须抛
 * {@link RfidException} 带可读原因，不静默丢弃或返回空结果冒充无标签。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface RfidCodec {

    /**
     * 所属频段。
     *
     * @return 频段
     */
    RfidBand band();

    /**
     * 编码盘存命令帧。
     *
     * @param request 读取请求
     * @param setting 读写器配置（功率/天线等下发口径）
     * @return 帧字节
     */
    byte[] encodeInventory(RfidReadRequest request, RfidSetting setting);

    /**
     * 解码盘存响应帧为标签列表。
     *
     * @param frame 响应帧字节
     * @return 标签列表（空列表表示无标签）
     * @throws RfidException 帧畸形或对端错误响应时抛出
     */
    List<RfidTag> decodeInventory(byte[] frame);

    /**
     * 编码读用户区命令帧。
     *
     * @param request 读取请求
     * @param setting 读写器配置
     * @return 帧字节
     */
    byte[] encodeRead(RfidReadRequest request, RfidSetting setting);

    /**
     * 解码读用户区响应帧为单个标签读数。
     *
     * @param frame 响应帧字节
     * @return 标签读数
     * @throws RfidException 帧畸形或对端错误响应时抛出
     */
    RfidTag decodeRead(byte[] frame);

    /**
     * 编码写用户区命令帧。
     *
     * @param request 写入请求
     * @param setting 读写器配置
     * @return 帧字节
     */
    byte[] encodeWrite(RfidWriteRequest request, RfidSetting setting);

    /**
     * 编码锁定命令帧。
     *
     * @param request 写入请求形态（目标/天线/口令）
     * @param scope   锁定范围
     * @param setting 读写器配置
     * @return 帧字节
     */
    byte[] encodeLock(RfidWriteRequest request, RfidLockScope scope, RfidSetting setting);

    /**
     * 解码写/锁确认帧（无业务载荷时只校验帧结构与错误码）。
     *
     * @param frame 响应帧字节
     * @throws RfidException 帧畸形或对端错误响应时抛出
     */
    void decodeAck(byte[] frame);
}
