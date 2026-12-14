package com.chua.rfid.support.parser;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.rfid.support.MethaneParser;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.model.MethaneReading;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 以太网型甲烷传感器内置解析器（说明书 Ver1.0 口径）。
 *
 * <p>两条通道同源解析：</p>
 * <ul>
 *   <li>Modbus TCP 寄存器（03 读保持寄存器）：0000H 湿度（0.1%RH）、
 *       0001H 温度（0.1℃）、0006H CH4 浓度（0.1ppm）；一次读 7 个寄存器
 *       （起始 0x0000）即覆盖三项，中间 0002H~0005H 为设备保留区跳过。</li>
 *   <li>私有主动上报帧（TCP/UDP 长连接）：帧头 {@code fe dc}（2 字节）、
 *       版本（1 字节，固定 0x01）、设备 ID（6 字节）、Session（4 字节）、
 *       数据长度（2 字节，大端）、类型（1 字节，0x30=48 为数据上报）、
 *       数据区（12 路 × 4 字节，大端有符号，依次为温度/湿度/…，单位同寄存器口径）、
 *       校验（1 字节，固定 0）。</li>
 * </ul>
 *
 * <p>SPI 别名：{@code modbus}、{@code ethernet}、{@code methane}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi({"modbus", "ethernet", "methane"})
public class EthernetMethaneParser implements MethaneParser {

    /**
     * 寄存器起始地址（0000H 湿度起）。
     */
    public static final int REGISTER_START = 0x0000;

    /**
     * 一次读取个数（覆盖 0000H~0006H，含中间保留区）。
     */
    public static final int REGISTER_COUNT = 7;

    /**
     * 湿度寄存器偏移（0000H）。
     */
    public static final int OFFSET_HUMIDITY = 0;

    /**
     * 温度寄存器偏移（0001H）。
     */
    public static final int OFFSET_TEMPERATURE = 1;

    /**
     * CH4 寄存器偏移（0006H）。
     */
    public static final int OFFSET_CH4 = 6;

    /**
     * 上报帧头（{@code fe dc}）。
     */
    public static final int FRAME_HEAD_0 = 0xFE;

    /**
     * 上报帧头第二字节（{@code dc}）。
     */
    public static final int FRAME_HEAD_1 = 0xDC;

    /**
     * 上报帧类型：数据上报。
     */
    public static final int FRAME_TYPE_DATA = 0x30;

    /**
     * 数据区路数（说明书 §5.4：12 路数据）。
     */
    public static final int DATA_CHANNELS = 12;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public EthernetMethaneParser() {
    }

    @Override
    public String name() {
        return "modbus";
    }

    @Override
    public boolean registerBased() {
        return true;
    }

    @Override
    public int registerStart() {
        return REGISTER_START;
    }

    @Override
    public int registerCount() {
        return REGISTER_COUNT;
    }

    @Override
    public MethaneReading parseRegisters(int[] registers, String deviceId, Map<String, Object> context) {
        if (registers == null || registers.length < REGISTER_COUNT) {
            throw new RfidException("甲烷寄存器不足: 需要 " + REGISTER_COUNT
                    + " 个，实际 " + (registers == null ? 0 : registers.length) + " 个");
        }
        long now = contextTimestamp(context);
        return new MethaneReading(
                deviceId,
                registers[OFFSET_CH4] * 0.1,
                signed16(registers[OFFSET_TEMPERATURE]) * 0.1,
                registers[OFFSET_HUMIDITY] * 0.1,
                now);
    }

    @Override
    public List<MethaneReading> parseFrame(byte[] frame, Map<String, Object> context) {
        if (frame == null || frame.length < 17) {
            throw new RfidException("甲烷上报帧过短: " + (frame == null ? 0 : frame.length) + " 字节");
        }
        if ((frame[0] & 0xFF) != FRAME_HEAD_0 || (frame[1] & 0xFF) != FRAME_HEAD_1) {
            throw new RfidException("甲烷上报帧头非法: "
                    + HexFormat.of().formatHex(new byte[]{frame[0], frame[1]}).toUpperCase()
                    + "（应为 FEDC）");
        }
        int version = frame[2] & 0xFF;
        if (version != 0x01) {
            throw new RfidException("甲烷上报帧版本不支持: 0x" + Integer.toHexString(version) + "（当前仅支持 01）");
        }
        String deviceId = HexFormat.of().formatHex(java.util.Arrays.copyOfRange(frame, 3, 9)).toUpperCase();
        int dataLength = ((frame[13] & 0xFF) << 8) | (frame[14] & 0xFF);
        int type = frame[15] & 0xFF;
        if (type != FRAME_TYPE_DATA) {
            throw new RfidException("甲烷上报帧类型不支持: 0x" + Integer.toHexString(type)
                    + "（当前仅支持数据上报 30）");
        }
        int headerBytes = 16;
        int expected = headerBytes + dataLength + 1;
        if (frame.length < expected) {
            throw new RfidException("甲烷上报帧截断: 数据长度=" + dataLength
                    + "，需 " + expected + " 字节，实际 " + frame.length + " 字节");
        }
        long now = contextTimestamp(context);
        // 说明书 §5.4 示例：数据区第一路（4 字节大端有符号）为温度、第二路为湿度，
        // 单位同寄存器口径（×0.1℃ / ×0.1%RH）；其余 10 路为备用通道，未确认口径前不臆测 CH4 路位。
        // 本帧归一为一行温湿度读数（CH4 走寄存器轮询通道取 0006H），后续路位确认后在此扩展。
        if (dataLength < 8) {
            throw new RfidException("甲烷上报帧数据区不足: 需要至少 8 字节温湿度，实际 " + dataLength + " 字节");
        }
        int tempRaw = int32(frame, headerBytes);
        int humidityRaw = int32(frame, headerBytes + 4);
        List<MethaneReading> readings = new ArrayList<>();
        readings.add(new MethaneReading(deviceId, null, tempRaw * 0.1, humidityRaw * 0.1, now));
        return readings;
    }

    /**
     * 解析上报帧并归一为单行读数（温湿度 + CH4 优先取寄存器口径通道）。
     *
     * <p>上报帧 12 路数据前两路为温度/湿度，CH4 在轮询通道取寄存器 0006H；
     * 本方法供长连接场景把一帧归一成一行温湿度读数（CH4 待后续路位确认后补）。</p>
     *
     * @param frame   上报帧字节
     * @param context 上下文，可为 null
     * @return 读数列表（首行即温湿度）
     */
    public List<MethaneReading> parseReportFrame(byte[] frame, Map<String, Object> context) {
        return parseFrame(frame, context);
    }

    private static int signed16(int value) {
        int masked = value & 0xFFFF;
        return masked > 0x7FFF ? masked - 0x10000 : masked;
    }

    private static int int32(byte[] frame, int offset) {
        return ((frame[offset] & 0xFF) << 24)
                | ((frame[offset + 1] & 0xFF) << 16)
                | ((frame[offset + 2] & 0xFF) << 8)
                | (frame[offset + 3] & 0xFF);
    }

    private static long contextTimestamp(Map<String, Object> context) {
        if (context != null && context.get("timestamp") instanceof Number number) {
            return number.longValue();
        }
        return System.currentTimeMillis();
    }
}
