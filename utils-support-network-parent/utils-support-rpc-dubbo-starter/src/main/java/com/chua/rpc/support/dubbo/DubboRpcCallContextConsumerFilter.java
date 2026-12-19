package com.chua.rpc.support.dubbo;

import com.chua.common.support.network.rpc.RpcCallContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.dubbo.common.constants.CommonConstants;
import org.apache.dubbo.common.extension.Activate;
import org.apache.dubbo.rpc.Filter;
import org.apache.dubbo.rpc.Invocation;
import org.apache.dubbo.rpc.Invoker;
import org.apache.dubbo.rpc.Result;
import org.apache.dubbo.rpc.RpcException;
import org.apache.dubbo.rpc.RpcContext;

import java.util.Map;

/**
 * Dubbo 侧的调用上下文出口（消费端）。
 *
 * <p>把当前线程上的 {@link RpcCallContext} 写进 Dubbo 附件，服务端由
 * {@link DubboRpcCallContextFilter} 还原。这样「同一套鉴权/审计逻辑」在 JSON-RPC 与
 * Dubbo 之间行为一致：调用方在发出前用 {@code RpcCallContext.bind(...)} 放好凭据即可。</p>
 *
 * <p>只在 consumer 侧生效；写完不清理附件，避免影响后续调用（附件随每次调用单独发送）。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Activate(group = CommonConstants.CONSUMER, order = -1000)
@Slf4j
public class DubboRpcCallContextConsumerFilter implements Filter {

    /**
     * 拦截 consumer 侧调用，把当前上下文写进附件。
     *
     * @param invoker    服务代理
     * @param invocation 调用信息
     * @return 调用结果
     * @throws RpcException 远程调用异常
     */
    @Override
    public Result invoke(Invoker<?> invoker, Invocation invocation) throws RpcException {
        RpcCallContext context = RpcCallContext.current();
        if (context != null) {
            try {
                RpcContext.getClientAttachment().setAttachment("remote.address", context.remoteAddress());
                for (Map.Entry<String, String> entry : context.headers().entrySet()) {
                    RpcContext.getClientAttachment().setAttachment(entry.getKey(), entry.getValue());
                }
            } catch (RuntimeException error) {
                log.warn("[rpc-dubbo] 透传调用上下文失败: {}", error.getMessage());
            }
        }
        return invoker.invoke(invocation);
    }
}
