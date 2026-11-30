package com.chua.common.support.network.invoker;

import com.chua.common.support.network.invoker.annotations.RemoteService;
import com.chua.common.support.spi.ServiceProvider;

/**
 * {@link Invoker} 工厂，自动选择当前环境最高优先级的 {@code Invoker} SPI 实现。
 *
 * <p>通过 SPI 机制按优先级自动选择可用的 {@code Invoker} 实现：</p>
 * <ol>
 *   <li>RetrofitHttpInvoker（order=100，需 retrofit2 依赖）</li>
 *   <li>RpcInvoker（order=50，RPC 协议调用）</li>
 *   <li>IpcInvoker（order=40，IPC 协议调用）</li>
 *   <li>HttpInvoker（order=0，默认兜底，无外部依赖）</li>
 * </ol>
 *
 * <p><b>直接式调用的实现不参与上面的默认选择</b>：{@code soap}、{@code httpclient}、
 * {@code orm} 以负 order 注册，{@link #getInvoker()} 仍解析到声明式 HTTP 兜底；
 * 它们只能按名称取用（{@link #getInvoker(String)}）或经 {@link #invoke(String, InvocationRequest)}
 * 提交请求。数据访问引擎不需要注册成 Invoker SPI——它本身就是 {@code Engine} 扩展，
 * 直接 {@code engine.invoke(...)} 即可。</p>
 *
 * <p><b>使用示例：</b></p>
 * <pre>{@code
 * // 接口标注 @RemoteService 注解，自动路由
 * \@RemoteService(url = "http://api.example.com", path = "/api")
 * public interface UserApi {
 *     \@GetMapping("/users/{id}")
 *     User getUser(@PathVariable("id") Long id);
 * }
 *
 * // 统一创建，自动根据 @RemoteService.protocol 选择 Invoker
 * UserApi api = InvokerFactory.create(UserApi.class);
 *
 * // 按名称手动指定协议
 * Invoker rpcInvoker = InvokerFactory.getInvoker("rpc");
 *
 * // 直接式调用：请求对象进、结果对象出（不需要声明接口）
 * HttpResult result = InvokerFactory.invoke("httpclient", HttpCall.get("http://host/health"), HttpResult.class);
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 * @see Invoker
 * @see HttpInvoker
 */
public class InvokerFactory {

    /**
     * 创建 InvokerFactory 实例
     */
    private InvokerFactory() {
    }

    /**
     * 获取当前环境最高优先级的 {@code Invoker} 实例。
     *
     * @return Invoker 实例，无可用的 SPI 实现时返回 null
     */
    public static Invoker getInvoker() {
        return ServiceProvider.of(Invoker.class).getPriority();
    }

    /**
     * 按 SPI 名称获取指定协议的 {@code Invoker} 实例。
     *
     * @param name SPI 名称，如 "http"、"rpc"、"ipc"、"soap"、"httpclient"、"orm"
     * @return Invoker 实例，未找到时返回 null
     */
    public static Invoker getInvoker(String name) {
        return ServiceProvider.of(Invoker.class).getExtension(name);
    }

    /**
     * 为指定接口创建动态代理。
     *
     * <p>优先读取接口上的 {@code @RemoteService} 注解的 {@code protocol} 属性
     * 自动选择对应的 Invoker 实现；无注解时使用最高优先级 Invoker。</p>
     *
     * @param <T>      接口类型
     * @param apiClass 接口类
     * @return 动态代理实现
     */
    public static <T> T create(Class<T> apiClass) {
        Invoker invoker = resolveInvoker(apiClass);
        if (invoker == null) {
            throw new IllegalStateException("未找到可用的 Invoker SPI 实现");
        }
        return invoker.create(apiClass);
    }

    /**
     * 按 SPI 名称创建动态代理。
     *
     * @param <T>      接口类型
     * @param name     SPI 名称，如 "http"、"rpc"、"ipc"
     * @param apiClass 接口类
     * @return 动态代理实现
     */
    public static <T> T create(String name, Class<T> apiClass) {
        return requireInvoker(name).create(apiClass);
    }

    /**
     * 按 SPI 名称直接发一次调用（不经过声明式代理）。
     *
     * <p>调用前校验实现是否接受该请求：不接受时抛 {@link IllegalArgumentException}，
     * 而不是让实现内部抛一个只有它自己看得懂的异常。</p>
     *
     * @param name     SPI 名称，如 "soap"、"httpclient"、"orm"
     * @param request  请求对象
     * @return 调用结果
     * @throws IllegalStateException    指定名称的实现不存在
     * @throws IllegalArgumentException 实现不接受该请求
     */
    public static Object invoke(String name, InvocationRequest request) {
        Invoker invoker = requireInvoker(name);
        if (!invoker.supports(request)) {
            throw new IllegalArgumentException(invoker.getClass().getSimpleName() + " 不接受该请求: "
                    + (request == null ? "null" : request.getClass().getName()));
        }
        return invoker.invoke(request);
    }

    /**
     * 按 SPI 名称直接发一次调用并把结果收窄为指定类型。
     *
     * @param name         SPI 名称
     * @param request      请求对象
     * @param responseType 期望的结果类型
     * @param <R>          结果类型
     * @return 调用结果
     * @see #invoke(String, InvocationRequest)
     */
    public static <R> R invoke(String name, InvocationRequest request, Class<R> responseType) {
        Invoker invoker = requireInvoker(name);
        if (!invoker.supports(request)) {
            throw new IllegalArgumentException(invoker.getClass().getSimpleName() + " 不接受该请求: "
                    + (request == null ? "null" : request.getClass().getName()));
        }
        return invoker.invoke(request, responseType);
    }

    /**
     * 按名称取实现，未命中时抛出可定位异常。
     *
     * @param name SPI 名称
     * @return Invoker 实例
     */
    private static Invoker requireInvoker(String name) {
        Invoker invoker = getInvoker(name);
        if (invoker == null) {
            throw new IllegalStateException("未找到名称为 " + name + " 的 Invoker SPI 实现");
        }
        return invoker;
    }

    /**
     * 根据接口上的 {@code @RemoteService} 注解解析对应的 Invoker 实现。
     *
     * @param apiClass 接口类
     * @return Invoker 实例
     */
    private static Invoker resolveInvoker(Class<?> apiClass) {
        RemoteService rs = apiClass.getAnnotation(RemoteService.class);
        if (rs != null) {
            String protocol = rs.protocol();
            if (!"http".equals(protocol)) {
                Invoker invoker = getInvoker(protocol);
                if (invoker != null) {
                    return invoker;
                }
            }
        }
        return getInvoker();
    }
}
