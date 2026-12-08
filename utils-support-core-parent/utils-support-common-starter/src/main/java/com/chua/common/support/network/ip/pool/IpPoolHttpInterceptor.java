package com.chua.common.support.network.ip.pool;

import com.chua.common.support.network.client.ClientRequest;
import com.chua.common.support.network.client.ClientResponse;
import com.chua.common.support.network.client.HttpInterceptor;

/**
 * HTTP 轮换拦截器：每次请求从 {@link IpPool} 借出一个出口 IP 作为代理发出。
 *
 * <p>由 {@code HttpClientBuilder.ipPool(pool)} 在未显式设置代理时自动挂载，
 * 也可手工 {@code client.addInterceptor(new IpPoolHttpInterceptor(pool))} 挂到任意客户端。</p>
 *
 * <p><b>语义：</b></p>
 * <ul>
 *   <li>池空或无可用条目时<b>不阻断请求</b>：按原样（无代理）发出，不伪造成功；</li>
 *   <li>仅借用 HTTP 条目（{@link IpEntry#isSocks5() socks5} 条目在 HTTP 客户端侧
 *       无法表达，跳过借用）；</li>
 *   <li>请求结束后按响应成败归还：{@link ClientResponse#isSuccess() 成功} 视为健康，
 *       其余与异常视为失败，失败累计达 {@code maxFails} 时条目被池剔除。</li>
 * </ul>
 *
 * <p><b>线程安全性：</b>池内部线程安全，拦截器实例可多线程共享。</p>
 *
 * @author CH
 * @since 4.0.0.51
 * @see IpPool
 * @see IpEntry
 */
public final class IpPoolHttpInterceptor implements HttpInterceptor {

    /**
     * IP 池。
     */
    private final IpPool pool;

    /**
     * 构造轮换拦截器。
     *
     * @param pool IP 池，为 null 时拦截器不生效（请求按原样发出）
     */
    public IpPoolHttpInterceptor(IpPool pool) {
        this.pool = pool;
    }

    /**
     * 借出出口 IP → 设置请求代理 → 放行 → 按结果归还。
     *
     * @param chain   拦截器链
     * @param request 当前请求（会被写入代理地址）
     * @return 响应对象
     * @throws Exception 网络异常
     */
    @Override
    public ClientResponse intercept(Chain chain, ClientRequest request) throws Exception {
        if (pool == null) {
            return chain.proceed(request);
        }
        IpEntry entry = pool.borrow();
        if (entry == null || entry.isSocks5()) {
            // 无可用条目或条目协议无法在 HTTP 客户端表达：按原样发出，不阻断
            return chain.proceed(request);
        }
        request.setProxy(entry.host(), entry.port());
        boolean healthy = false;
        try {
            ClientResponse response = chain.proceed(request);
            healthy = response != null && response.isSuccess();
            return response;
        } finally {
            pool.release(entry, healthy);
        }
    }
}
