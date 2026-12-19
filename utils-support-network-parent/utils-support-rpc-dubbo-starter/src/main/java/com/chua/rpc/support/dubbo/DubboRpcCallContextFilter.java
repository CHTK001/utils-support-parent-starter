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
 * Dubbo 侧的调用上下文桥（服务端）。
 *
 * <p>把 Dubbo 附件（{@link RpcContext#getServerAttachment()}）转成协议无关的
 * {@link RpcCallContext}，业务侧（鉴权网关、限流、审计）无需关心底层是 JSON-RPC 还是 Dubbo。</p>
 *
 * <p>只在 provider 侧生效；调用结束（含异常）必须清除线程上下文，否则线程池复用会串号。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Activate(group = CommonConstants.PROVIDER, order = -1000)
@Slf4j
public class DubboRpcCallContextFilter implements Filter {

    /**
     * 拦截 provider 侧调用并把附件绑定到 {@link RpcCallContext}。
     *
     * @param invoker    服务代理
     * @param invocation 调用信息
     * @return 调用结果
     * @throws RpcException 远程调用异常
     */
    @Override
    public Result invoke(Invoker<?> invoker, Invocation invocation) throws RpcException {
        Map<String, String> attachments;
        try {
            attachments = RpcContext.getServerAttachment().getAttachments();
        } catch (RuntimeException error) {
            attachments = null;
        }
        String serviceName = invoker == null ? null : invoker.getInterface().getName();
        String remoteAddress = attachment(attachments, "remote.address");
        try {
            RpcCallContext.bind(serviceName, attachments, remoteAddress);
        } catch (RuntimeException error) {
            log.warn("[rpc-dubbo] 绑定调用上下文失败: {}", error.getMessage());
        }
        try {
            return invoker.invoke(invocation);
        } finally {
            RpcCallContext.clear();
        }
    }

    /**
     * 取附件值（大小写不敏感）。
     *
     * @param attachments 附件
     * @param name        键
     * @return 值；不存在时 null
     */
    private static String attachment(Map<String, String> attachments, String name) {
        if (attachments == null || attachments.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, String> entry : attachments.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
