package com.chua.bacnet.support;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * BACnet/IP 客户端：自带 BVLC + NPDU + APDU 编解码（不依赖第三方 BACnet 库）。
 *
 * <p>支持：</p>
 * <ul>
 *   <li>{@link #whoIs()}：广播 Who-Is，收集窗口内的 I-Am，返回设备实例号列表；</li>
 *   <li>{@link #readProperty(int, int, int)}：Confirmed-REQ ReadProperty → ComplexACK，
 *       解码常用应用类型（布尔/无符号/有符号/实数/双精度/八位串/字符串/枚举/对象标识）。</li>
 * </ul>
 *
 * <p>对端只做单播读取时不需要固定本端端口；{@link BacnetSetting#setLocalPort(int)} 用于
 * 需要接收订阅通知（COV）等场景，被动能力当前未接入。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public class BacnetClient implements AutoCloseable {

    /**
     * BACnet 对象类型：模拟输入
     */
    public static final int OBJECT_ANALOG_INPUT = 0;

    /**
     * BACnet 对象类型：模拟输出
     */
    public static final int OBJECT_ANALOG_OUTPUT = 1;

    /**
     * BACnet 对象类型：模拟量
     */
    public static final int OBJECT_ANALOG_VALUE = 2;

    /**
     * BACnet 对象类型：二进制输入
     */
    public static final int OBJECT_BINARY_INPUT = 3;

    /**
     * BACnet 对象类型：二进制输出
     */
    public static final int OBJECT_BINARY_OUTPUT = 4;

    /**
     * BACnet 对象类型：二进制值
     */
    public static final int OBJECT_BINARY_VALUE = 5;

    /**
     * BACnet 对象类型：设备
     */
    public static final int OBJECT_DEVICE = 8;

    /**
     * 属性：Present_Value
     */
    public static final int PROP_PRESENT_VALUE = 85;

    /**
     * 属性：Object_Name
     */
    public static final int PROP_OBJECT_NAME = 77;

    /**
     * 属性：Status_Flags
     */
    public static final int PROP_STATUS_FLAGS = 111;

    private final BacnetSetting setting;

    private DatagramSocket socket;

    private InetAddress deviceAddress;

    private int devicePort;

    private int invokeId = 1;

    /**
     * 构造客户端（不打开 socket）。
     *
     * @param setting 配置
     */
    public BacnetClient(BacnetSetting setting) {
        if (setting == null) {
            throw new IllegalArgumentException("BACnet 配置不能为空");
        }
        setting.validate();
        this.setting = setting;
    }

    /**
     * 打开 socket（幂等）。
     *
     * @throws IOException 绑定失败
     */
    public void open() throws IOException {
        if (socket != null && !socket.isClosed()) {
            return;
        }
        socket = new DatagramSocket(setting.getLocalPort(), InetAddress.getByName(setting.getHost()));
        socket.setSoTimeout(setting.getTimeout());
        deviceAddress = InetAddress.getByName(setting.getHost());
        devicePort = setting.getPort();
    }

    /**
     * 是否已打开。
     *
     * @return true 表示 socket 可用
     */
    public boolean isOpen() {
        return socket != null && !socket.isClosed();
    }

    /**
     * 读取指定对象/属性（单播）。
     *
     * @param objectType 对象类型（{@link #OBJECT_ANALOG_INPUT} 等）
     * @param instance   对象实例号
     * @param propertyId 属性 ID（{@link #PROP_PRESENT_VALUE} 等）
     * @return 解码后的值
     * @throws IOException 网络或协议失败
     */
    public Object readProperty(int objectType, int instance, int propertyId) throws IOException {
        open();
        int invoke = invokeId++ & 0xFF;
        byte[] request = readPropertyRequest(invoke, objectType, instance, propertyId);
        socket.send(new DatagramPacket(request, request.length, deviceAddress, devicePort));
        byte[] response = receive();
        return parseComplexAck(response, invoke);
    }

    /**
     * 广播 Who-Is 并收集 I-Am（窗口 = {@link BacnetSetting#getTimeout()}）。
     *
     * @return 设备实例号列表（可能为空）
     * @throws IOException 网络失败
     */
    public List<Integer> whoIs() throws IOException {
        open();
        byte[] request = new byte[]{(byte) 0x81, 0x0B, 0x00, 0x08, 0x01, 0x00, 0x10, 0x08};
        socket.send(new DatagramPacket(request, request.length, deviceAddress, devicePort));
        List<Integer> devices = new ArrayList<>();
        long deadline = System.currentTimeMillis() + setting.getTimeout();
        while (System.currentTimeMillis() < deadline) {
            try {
                byte[] packet = receive();
                int deviceId = parseIAm(packet);
                if (deviceId >= 0 && !devices.contains(deviceId)) {
                    devices.add(deviceId);
                }
            } catch (SocketTimeoutException e) {
                break;
            }
        }
        return devices;
    }

    @Override
    public void close() {
        DatagramSocket current = this.socket;
        this.socket = null;
        if (current != null && !current.isClosed()) {
            current.close();
        }
    }

    /**
     * 构造 ReadProperty 确认请求：BVLC(0x81 0x0A) + NPDU(01 04) + Confirmed-REQ。
     *
     * @param invoke     调用 ID
     * @param objectType 对象类型
     * @param instance   实例号
     * @param propertyId 属性 ID
     * @return 报文
     */
    private static byte[] readPropertyRequest(int invoke, int objectType, int instance, int propertyId) {
        long objectId = ((long) (objectType & 0x3FF) << 22) | (instance & 0x3FFFFF);
        byte[] f = new byte[17];
        // BVLC：Original-Unicast，长度 = 整帧 17 字节
        f[0] = (byte) 0x81;
        f[1] = 0x0A;
        f[2] = 0x00;
        f[3] = 0x11;
        // NPDU：version 1，控制 0x04（本地单播、期待回复）
        f[4] = 0x01;
        f[5] = 0x04;
        // APDU：Confirmed-REQ，max-APDU 0x05（1476），invoke，service ReadProperty(0x0C)
        f[6] = 0x00;
        f[7] = 0x05;
        f[8] = (byte) invoke;
        f[9] = 0x0C;
        // context tag 0（对象标识，4 字节）
        f[10] = 0x0C;
        f[11] = (byte) ((objectId >> 24) & 0xFF);
        f[12] = (byte) ((objectId >> 16) & 0xFF);
        f[13] = (byte) ((objectId >> 8) & 0xFF);
        f[14] = (byte) (objectId & 0xFF);
        // context tag 1（属性 ID，1 字节）
        f[15] = 0x19;
        f[16] = (byte) propertyId;
        return f;
    }

    /**
     * 收一个数据报（按 socket 超时）。
     *
     * @return 报文
     * @throws IOException 超时或网络失败
     */
    private byte[] receive() throws IOException {
        byte[] buffer = new byte[1500];
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);
        byte[] data = new byte[packet.getLength()];
        System.arraycopy(buffer, 0, data, 0, data.length);
        return data;
    }

    /**
     * 解析 I-Am，返回设备实例号；非 I-Am 返回 -1。
     *
     * @param packet 报文
     * @return 设备实例号
     */
    static int parseIAm(byte[] packet) {
        int apdu = apduOffset(packet);
        if (apdu < 0 || packet.length < apdu + 6) {
            return -1;
        }
        if ((packet[apdu] & 0xFF) != 0x10 || (packet[apdu + 1] & 0xFF) != 0x00) {
            return -1;
        }
        long objectId = ((long) (packet[apdu + 2] & 0xFF) << 24)
                | ((packet[apdu + 3] & 0xFF) << 16)
                | ((packet[apdu + 4] & 0xFF) << 8)
                | (packet[apdu + 5] & 0xFF);
        return (int) (objectId & 0x3FFFFF);
    }

    /**
     * 解析 ComplexACK 的 ReadProperty 结果。
     *
     * @param packet 报文
     * @param invoke 期望的调用 ID
     * @return 解码值
     * @throws IOException 非 ComplexACK / 调用 ID 不匹配 / 报文非法
     */
    static Object parseComplexAck(byte[] packet, int invoke) throws IOException {
        int apdu = apduOffset(packet);
        if (apdu < 0 || packet.length < apdu + 3) {
            throw new IOException("BACnet 响应缺少 APDU");
        }
        int pduType = packet[apdu] & 0xFF;
        int respInvoke = packet[apdu + 1] & 0xFF;
        if (pduType == 0x50) {
            throw new IOException("BACnet 设备返回 Error PDU");
        }
        if (pduType == 0x60) {
            throw new IOException("BACnet 设备返回 Reject PDU");
        }
        if (pduType != 0x30) {
            throw new IOException("BACnet 响应不是 ComplexACK: 0x" + Integer.toHexString(pduType));
        }
        if (respInvoke != invoke) {
            throw new IOException("BACnet 调用 ID 不匹配: 期望 " + invoke + "，实际 " + respInvoke);
        }
        int pos = apdu + 3;
        // 跳过对象/属性上下文标签，找 opening tag 0x3E。
        // 注意：上下文标签的 class 位是 0x08，长度只占低 3 位（0x07），不能按应用标签的 0x0F 取。
        while (pos < packet.length && (packet[pos] & 0xFF) != 0x3E) {
            int tag = packet[pos] & 0xFF;
            boolean context = (tag & 0x08) != 0;
            int len = context ? (tag & 0x07) : (tag & 0x0F);
            pos++;
            if (len == 5) {
                int extended = packet[pos++] & 0xFF;
                if (extended == 254) {
                    len = ((packet[pos] & 0xFF) << 8) | (packet[pos + 1] & 0xFF);
                    pos += 2;
                } else if (extended == 255) {
                    len = ((packet[pos] & 0xFF) << 24) | ((packet[pos + 1] & 0xFF) << 16)
                            | ((packet[pos + 2] & 0xFF) << 8) | (packet[pos + 3] & 0xFF);
                    pos += 4;
                } else {
                    len = extended;
                }
            }
            pos += len;
        }
        if (pos >= packet.length) {
            throw new IOException("BACnet ComplexACK 缺少值（opening tag）");
        }
        pos++;
        return decodeApplication(packet, pos);
    }

    /**
     * 定位 APDU 起点：BVLC(4) + NPDU（控制字节无地址时共 2 字节）。
     *
     * @param packet 报文
     * @return APDU 偏移；非 BACnet/IP 返回 -1
     */
    static int apduOffset(byte[] packet) {
        if (packet.length < 6 || (packet[0] & 0xFF) != 0x81) {
            return -1;
        }
        int control = packet[5] & 0xFF;
        int offset = 6;
        if ((control & 0x20) != 0) {
            // 目的地址（DNET/DLEN/DADR）与源地址：本模块不做路由，跳过长度字段
            int dlen = packet[offset + 1] & 0xFF;
            offset += 2 + dlen + 3;
            if ((control & 0x08) != 0) {
                int slen = packet[offset + 1] & 0xFF;
                offset += 2 + slen + 3;
            }
            if ((control & 0x20) != 0) {
                offset++;
            }
        }
        return offset;
    }

    /**
     * 解码应用标签值。
     *
     * @param packet 报文
     * @param start  起始位置（指向标签字节）
     * @return 解码值
     * @throws IOException 标签非法
     */
    static Object decodeApplication(byte[] packet, int start) throws IOException {
        if (start >= packet.length) {
            throw new IOException("BACnet 值缺失");
        }
        int tag = packet[start] & 0xFF;
        int type = tag >> 4;
        int length = tag & 0x0F;
        int pos = start + 1;
        if (type == 1) {
            return length != 0;
        }
        if (length == 5) {
            int extended = packet[pos++] & 0xFF;
            if (extended == 254) {
                length = ((packet[pos] & 0xFF) << 8) | (packet[pos + 1] & 0xFF);
                pos += 2;
            } else if (extended == 255) {
                length = ((packet[pos] & 0xFF) << 24) | ((packet[pos + 1] & 0xFF) << 16)
                        | ((packet[pos + 2] & 0xFF) << 8) | (packet[pos + 3] & 0xFF);
                pos += 4;
            } else {
                length = extended;
            }
        }
        if (pos + length > packet.length) {
            throw new IOException("BACnet 值长度越界: type=" + type + " len=" + length);
        }
        return switch (type) {
            case 2 -> unsigned(packet, pos, length);
            case 3 -> signed(packet, pos, length);
            case 4 -> Float.intBitsToFloat((int) unsigned(packet, pos, 4));
            case 5 -> Double.longBitsToDouble(unsigned(packet, pos, 8));
            case 6 -> hex(packet, pos, length);
            case 7 -> {
                int charset = packet[pos] & 0xFF;
                yield new String(packet, pos + 1, length - 1, charset == 0
                        ? java.nio.charset.StandardCharsets.UTF_8
                        : java.nio.charset.StandardCharsets.ISO_8859_1);
            }
            case 8 -> hex(packet, pos, length);
            case 9 -> unsigned(packet, pos, length);
            case 10, 11 -> hex(packet, pos, length);
            case 12 -> hex(packet, pos, length);
            default -> {
                Map<String, Object> raw = new LinkedHashMap<>();
                raw.put("type", type);
                raw.put("hex", hex(packet, pos, length));
                yield raw;
            }
        };
    }

    private static long unsigned(byte[] packet, int pos, int length) {
        long value = 0;
        for (int i = 0; i < length; i++) {
            value = (value << 8) | (packet[pos + i] & 0xFF);
        }
        return value;
    }

    private static long signed(byte[] packet, int pos, int length) {
        long value = unsigned(packet, pos, length);
        if (length < 8) {
            long signBit = 1L << (length * 8 - 1);
            if ((value & signBit) != 0) {
                value -= 1L << (length * 8);
            }
        }
        return value;
    }

    private static String hex(byte[] packet, int pos, int length) {
        StringBuilder sb = new StringBuilder(length * 2);
        for (int i = 0; i < length; i++) {
            sb.append(String.format("%02X", packet[pos + i]));
        }
        return sb.toString();
    }

    /**
     * 对象类型名 → BACnet 对象类型号。
     *
     * @param name 名称（如 analogInput）
     * @return 类型号，未知按 analogInput 处理
     */
    public static int objectTypeOf(String name) {
        if (name == null || name.isBlank()) {
            return OBJECT_ANALOG_INPUT;
        }
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "analogoutput" -> OBJECT_ANALOG_OUTPUT;
            case "analogvalue" -> OBJECT_ANALOG_VALUE;
            case "binaryinput" -> OBJECT_BINARY_INPUT;
            case "binaryoutput" -> OBJECT_BINARY_OUTPUT;
            case "binaryvalue" -> OBJECT_BINARY_VALUE;
            case "device" -> OBJECT_DEVICE;
            default -> OBJECT_ANALOG_INPUT;
        };
    }

    /**
     * 属性名 → 属性 ID。
     *
     * @param name 名称（如 presentValue）
     * @return 属性 ID，未知按 Present_Value 处理
     */
    public static int propertyOf(String name) {
        if (name == null || name.isBlank()) {
            return PROP_PRESENT_VALUE;
        }
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "objectname" -> PROP_OBJECT_NAME;
            case "statusflags" -> PROP_STATUS_FLAGS;
            default -> PROP_PRESENT_VALUE;
        };
    }
}
