package com.chua.opentelemetry.support.otlp.transfer;

import com.chua.common.support.network.server.transfer.HttpTransferConnector;
import com.chua.common.support.network.server.transfer.TransferCapability;
import com.chua.common.support.network.server.transfer.TransferConnector;
import com.chua.common.support.network.server.transfer.TransferContext;
import com.chua.common.support.network.server.transfer.TransferFrame;
import com.chua.common.support.network.server.transfer.TransferStatus;
import reactor.core.publisher.Flux;

/**
 * OTLP 转换连接器基类。
 * <p>
 * 只做「载荷转换」，转发仍交给 {@link HttpTransferConnector}：子类改写请求帧的载荷或
 * 元数据后原样沿用同一条 HTTP 链路，避免每个兼容模式各造一份客户端与超时/代理逻辑。
 * </p>
 *
 * @author CH
 * @since 4.0.0.51
 */
abstract class AbstractOtlpTransferConnector implements TransferConnector {

    /**
     * 转发连接器
     */
    private final TransferConnector delegate = new HttpTransferConnector();

    @Override
    public Flux<TransferFrame> transfer(TransferContext context, Flux<TransferFrame> frames) {
        return delegate.transfer(context, frames.map(this::transform));
    }

    @Override
    public TransferCapability capability() {
        return new TransferCapability(name(), "otlp-json", "otlp-json");
    }

    @Override
    public boolean isAvailable() {
        return delegate.isAvailable();
    }

    @Override
    public TransferStatus status() {
        return delegate.status();
    }

    /**
     * 连接器名称（与 SPI 扩展名一致）
     *
     * @return 名称
     */
    protected abstract String name();

    /**
     * 转换单帧；无法识别时原样返回
     *
     * @param frame 输入帧
     * @return 输出帧
     */
    protected abstract TransferFrame transform(TransferFrame frame);

    /**
     * 是否是带载荷的请求帧
     *
     * @param frame 帧
     * @return 可转换返回 true
     */
    protected static boolean convertible(TransferFrame frame) {
        return frame != null && frame.type() == TransferFrame.Type.REQUEST
                && frame.payload() instanceof byte[] bytes && bytes.length > 0;
    }

    /**
     * 替换载荷并保留元数据
     *
     * @param frame   原帧
     * @param payload 新载荷
     * @return 新帧
     */
    protected static TransferFrame withPayload(TransferFrame frame, byte[] payload) {
        return new TransferFrame(frame.type(), payload, frame.metadata());
    }

    /**
     * 替换载荷与元数据
     *
     * @param frame    原帧
     * @param payload  新载荷
     * @param metadata 新元数据
     * @return 新帧
     */
    protected static TransferFrame withPayload(TransferFrame frame, byte[] payload,
                                               java.util.Map<String, Object> metadata) {
        return new TransferFrame(frame.type(), payload, metadata);
    }
}
