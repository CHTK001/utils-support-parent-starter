package com.chua.rfid.support;

import com.chua.rfid.support.model.MethaneReading;

import java.util.List;
import java.util.Map;

/**
 * 甲烷传感器语义解析 SPI（寄存器值/上报帧 → 统一读数行）。
 *
 * <p>只做「协议无关的语义归一」：Modbus 寄存器原值、三方上报帧字节都过本层
 * 变为 {@link MethaneReading}，采集器与管线只消费读数行，不再认寄存器地址与帧头。
 * 新增厂商 = 新增一个实现 + {@code META-INF/extensions/com.chua.rfid.support.MethaneParser}
 * 索引一行；取用方按配置名经 {@link com.chua.common.support.spi.ServiceProvider} 取。</p>
 *
 * <p>畸形帧/越界值必须抛 {@link RfidException} 带可读原因，不静默丢弃或返回空读数。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public interface MethaneParser {

    /**
     * 解析器名称（配置按此名取用，如 {@code modbus}、{@code ethernet}）。
     *
     * @return 名称
     */
    String name();

    /**
     * 注入配置（对应采集器 config 表里的 {@code parserScript/parserEngine/parserMode} 等键）。
     *
     * <p>需要脚本路径/引擎等构造参数的解析器（如脚本解析器）实现本方法，
     * 由采集器在按名取到实例后、启动前统一调用。无需配置的实现可不覆盖。</p>
     *
     * @param config 配置表，可为 null（实现方应忽略空配置）
     */
    default void configure(java.util.Map<String, Object> config) {
    }

    /**
     * 是否走 Modbus 寄存器轮询通道（true 时采集器用 ModbusClient 读寄存器）。
     *
     * @return true 表示寄存器通道
     */
    boolean registerBased();

    /**
     * 轮询起始寄存器地址（{@link #registerBased()} 为 true 时有效，
     * 一次读 {@link #registerCount()} 个寄存器覆盖湿度/温度/CH4 三项）。
     *
     * @return 起始地址
     */
    int registerStart();

    /**
     * 一次读取的寄存器个数（湿度+温度+CH4 三项跨度，说明书口径为 7）。
     *
     * @return 寄存器个数
     */
    int registerCount();

    /**
     * Modbus 寄存器原值 → 读数（寄存器通道）。
     *
     * @param registers 保持寄存器原值数组（16 位无符号，长度须与 {@link #registerCount()} 一致）
     * @param deviceId  设备标识（从站地址文本）；未知传 null
     * @param context   上下文（源名/时刻等，可为 null）
     * @return 读数行
     * @throws RfidException 寄存器不足或值越界时抛出
     */
    MethaneReading parseRegisters(int[] registers, String deviceId, Map<String, Object> context);

    /**
     * 上报帧字节 → 读数列表（长连接通道，一帧可含多路数据）。
     *
     * @param frame   完整一帧字节
     * @param context 上下文（源名/时刻等，可为 null）
     * @return 读数列表（空表示本帧无有效数据）
     * @throws RfidException 帧头/长度/校验不合法时抛出
     */
    List<MethaneReading> parseFrame(byte[] frame, Map<String, Object> context);
}
