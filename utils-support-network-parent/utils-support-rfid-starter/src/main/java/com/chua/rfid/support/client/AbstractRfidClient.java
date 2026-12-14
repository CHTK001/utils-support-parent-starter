package com.chua.rfid.support.client;

import com.chua.common.support.spi.ServiceProvider;
import com.chua.rfid.support.RfidCodec;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.RfidReader;
import com.chua.rfid.support.RfidSetting;
import com.chua.rfid.support.model.RfidLockScope;
import com.chua.rfid.support.model.RfidReadRequest;
import com.chua.rfid.support.model.RfidTag;
import com.chua.rfid.support.model.RfidWriteRequest;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * RFID 客户端通道基类：交换逻辑、重试与串行化共用，子类只管通道打开/收发。
 *
 * <p>编解码按频段经 {@link RfidCodec} SPI 取（名称原样取失败再小写重试，
 * 与脚本采集器同口径），未注册时回落通用文本编解码 {@code text}。
 * 命令串行：同一实例同一时刻只有一条命令在通道上（写口令/锁定更须串行）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public abstract class AbstractRfidClient implements RfidReader {

    /**
     * 默认编解码名（未按频段注册时的回落）。
     */
    public static final String DEFAULT_CODEC = "text";

    private final RfidSetting setting;

    private final ReentrantLock commandLock = new ReentrantLock();

    private volatile boolean connected;

    /**
     * 创建客户端。
     *
     * @param setting 配置（可为默认配置）
     */
    protected AbstractRfidClient(RfidSetting setting) {
        this.setting = setting == null ? RfidSetting.defaults() : setting;
    }

    /**
     * 创建客户端（默认配置）。
     */
    protected AbstractRfidClient() {
        this(RfidSetting.defaults());
    }

    @Override
    public RfidSetting getSetting() {
        return setting;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    /**
     * 标记连接状态（子类打开/关闭通道时调用）。
     *
     * @param connected 连接状态
     */
    protected void setConnected(boolean connected) {
        this.connected = connected;
    }

    @Override
    public final void connect() {
        setting.validate();
        openChannel();
        connected = true;
    }

    /**
     * 打开通道（TCP 建连 / 串口打开）。
     *
     * @throws RfidException 打开失败时抛出
     */
    protected abstract void openChannel();

    /**
     * 发送一帧并读取完整响应帧。
     *
     * @param frame 请求帧
     * @return 响应帧字节
     * @throws RfidException 通道失败时抛出
     */
    protected abstract byte[] exchange(byte[] frame);

    /**
     * 关闭通道并释放资源。
     */
    protected abstract void closeChannel();

    /**
     * 描述端点（日志与错误信息用）。
     *
     * @return 端点描述
     */
    protected abstract String describeEndpoint();

    /**
     * 按频段解析编解码：先按频段 SPI 名取，取不到回落通用文本编解码。
     *
     * @param band 频段
     * @return 编解码实现
     */
    protected RfidCodec codecFor(com.chua.rfid.support.RfidBand band) {
        com.chua.rfid.support.RfidBand effective = band == null ? setting.getBand() : band;
        if (effective != null) {
            RfidCodec byBand = lookup(effective.getSpiType());
            if (byBand != null) {
                return byBand;
            }
            RfidCodec byAlias = lookup(effective.getAlias());
            if (byAlias != null) {
                return byAlias;
            }
        }
        RfidCodec fallback = lookup(DEFAULT_CODEC);
        if (fallback == null) {
            throw new RfidException("未找到 RFID 编解码实现: " + effective
                    + "（频段名与回落名 " + DEFAULT_CODEC + " 均未注册）");
        }
        return fallback;
    }

    private static RfidCodec lookup(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            RfidCodec codec = ServiceProvider.of(RfidCodec.class).getExtension(name);
            if (codec != null) {
                return codec;
            }
        } catch (RuntimeException ignored) {
            // 按名未命中走小写重试与回落
        }
        String lower = name.trim().toLowerCase(java.util.Locale.ROOT);
        if (!lower.equals(name)) {
            try {
                return ServiceProvider.of(RfidCodec.class).getExtension(lower);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    @Override
    public List<RfidTag> inventory(RfidReadRequest request) {
        return runLocked(() -> {
            RfidCodec codec = codecFor(request == null ? null : request.band());
            byte[] frame = codec.encodeInventory(request, setting);
            byte[] response = exchangeWithRetry(frame);
            return codec.decodeInventory(response);
        });
    }

    @Override
    public RfidTag readTag(RfidReadRequest request) {
        return runLocked(() -> {
            RfidCodec codec = codecFor(request == null ? null : request.band());
            byte[] frame = codec.encodeRead(request, setting);
            byte[] response = exchangeWithRetry(frame);
            return codec.decodeRead(response);
        });
    }

    @Override
    public void writeTag(RfidWriteRequest request) {
        runLocked(() -> {
            RfidCodec codec = codecFor(request == null ? null : request.band());
            byte[] frame = codec.encodeWrite(request, setting);
            byte[] response = exchangeWithRetry(frame);
            codec.decodeAck(response);
            return null;
        });
    }

    @Override
    public void lockTag(RfidWriteRequest request, RfidLockScope scope) {
        if (scope == null || !scope.isLocking()) {
            throw new RfidException("RFID 锁定范围不合法（OPEN 不是锁定动作）: " + scope);
        }
        runLocked(() -> {
            RfidCodec codec = codecFor(request == null ? null : request.band());
            byte[] frame = codec.encodeLock(request, scope, setting);
            byte[] response = exchangeWithRetry(frame);
            codec.decodeAck(response);
            return null;
        });
    }

    @Override
    public final void close() {
        connected = false;
        closeChannel();
    }

    /**
     * 带重试的单帧交换：重试只覆盖通道异常与对端忙，不覆盖协议错误帧。
     *
     * @param frame 请求帧
     * @return 响应帧
     */
    protected byte[] exchangeWithRetry(byte[] frame) {
        int maxAttempts = Math.max(1, setting.getRetries() + 1);
        RfidException last = null;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                return exchange(frame);
            } catch (RfidException e) {
                last = e;
                if (e.getErrorCode() != RfidException.DEVICE_BUSY && e.isProtocolException()) {
                    throw e;
                }
                if (attempt + 1 >= maxAttempts) {
                    throw e;
                }
            }
        }
        throw last == null ? new RfidException("RFID 命令交换失败: " + describeEndpoint()) : last;
    }

    /**
     * 命令串行执行（同一实例单连接/单串口）。
     *
     * @param action 命令体
     * @param <T>    结果类型
     * @return 结果
     */
    protected <T> T runLocked(java.util.function.Supplier<T> action) {
        commandLock.lock();
        try {
            if (!connected) {
                throw new RfidException("RFID 读写器未连接: " + describeEndpoint() + "，请先 connect()");
            }
            return action.get();
        } finally {
            commandLock.unlock();
        }
    }
}
