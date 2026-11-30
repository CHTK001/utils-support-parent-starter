package com.chua.common.support.network.invoker;

import com.chua.common.support.network.invoker.filter.InjectCallback;

/**
 * 服务调用器顶层接口：把「一次调用」收敛成统一门面。
 *
 * <p>契约包含两类能力，实现按自身协议选择支持哪一类；<b>不支持的那一类由默认方法
 * 明确拒绝</b>（抛 {@link UnsupportedOperationException} 并说明该实现支持什么），
 * 不返回 null、不静默空操作：</p>
 * <ol>
 *   <li><b>声明式代理</b> — {@link #create(Class)} / {@link #createNew(Class)}：
 *       把注解接口翻译成远程调用代理（HTTP / RPC / IPC）；</li>
 *   <li><b>直接式调用</b> — {@link #invoke(InvocationRequest)}：请求对象进、结果对象出，
 *       不需要先声明接口（SOAP、HTTP 原样调用、数据访问引擎、ORM 仓储）。</li>
 * </ol>
 *
 * <p><b>能力探测</b>：直接式调用前用 {@link #supports(InvocationRequest)} 判断当前实现
 * 是否接受该请求；按名称取实现用 {@link InvokerFactory#getInvoker(String)}，按协议
 * 直接发一次调用用 {@link InvokerFactory#invoke(String, InvocationRequest)}。</p>
 *
 * <p><b>为什么要两类能力</b>：SOAP 的 operation/namespace 来自 WSDL 而非注解接口，
 * 数据访问引擎更是本地执行、没有「远端接口」可代理。若契约只保留声明式代理，这些实现
 * 就只能把 {@code create} 写成空壳，调用方拿到 null 才在运行时炸；反之若只保留直接式
 * 调用，HTTP/RPC 已成熟的「注解接口 → 代理」链路会被迫外移。故契约同时声明两类，
 * 由实现自报支持范围。</p>
 *
 * @author CH
 * @since 4.0.0.42
 * @see HttpInvoker
 * @see InvokerFactory
 * @see InvocationRequest
 */
public interface Invoker {

    /**
     * 为指定接口创建动态代理（带缓存）。
     *
     * <p>默认拒绝：声明式代理是 HTTP / RPC / IPC 实现的能力，SOAP 与数据访问类实现
     * 应调用 {@link #invoke(InvocationRequest)}，不要用空实现冒充。</p>
     *
     * @param apiClass 接口类
     * @param <T>      接口类型
     * @return 动态代理实例
     * @throws UnsupportedOperationException 当前实现不支持声明式代理
     */
    default <T> T create(Class<T> apiClass) {
        throw unsupported("声明式代理（create）", "请改用 invoke(InvocationRequest) 直接提交请求");
    }

    /**
     * 创建新的动态代理实例（不缓存）。
     *
     * @param apiClass 接口类
     * @param <T>      接口类型
     * @return 动态代理实例
     * @throws UnsupportedOperationException 当前实现不支持声明式代理
     * @see #create(Class)
     */
    default <T> T createNew(Class<T> apiClass) {
        throw unsupported("声明式代理（createNew）", "请改用 invoke(InvocationRequest) 直接提交请求");
    }

    /**
     * 添加注入规则，在每次远程调用时将回调结果注入到上下文中。
     *
     * <p>与 {@code @RemoteInject} 注解功能一致，支持编程式注入。
     * target 格式与 {@code @RemoteInject.target()} 相同：</p>
     * <ul>
     *   <li>{@code "headers.X"} — 注入到请求头 {@code X}</li>
     *   <li>{@code "attributes.X"} — 注入到共享属性 {@code X}</li>
     * </ul>
     *
     * <p><b>使用示例：</b></p>
     * <pre>{@code
     * Invoker invoker = InvokerFactory.getInvoker("http")
     *     .addInject("headers.Authorization", ctx -> "Bearer " + TokenManager.getToken());
     * UserApi api = invoker.create(UserApi.class);
     * }</pre>
     *
     * <p>只对声明式代理生效；直接式调用没有「注入上下文」这一步，默认实现原样返回
     * 当前实例，便于链式写法不变。</p>
     *
     * @param target  注入目标路径
     * @param callback 注入回调，每次调用时执行
     * @return 当前 Invoker 实例（链式调用）
     */
    default Invoker addInject(String target, InjectCallback callback) {
        return this;
    }

    /**
     * 判断当前实现是否支持该直接式调用请求。
     *
     * <p>只回答「请求形状是否被接受」，不探测远端是否可达、不发起任何网络或数据库操作。</p>
     *
     * @param request 请求对象，可为 null
     * @return true 表示可以把该请求交给 {@link #invoke(InvocationRequest)}
     */
    default boolean supports(InvocationRequest request) {
        return false;
    }

    /**
     * 同步执行一次直接式调用：请求对象进、结果对象出。
     *
     * <p>结果类型由协议与请求决定（SOAP → {@code SoapResponse}，HTTP → {@code HttpResult}，
     * 数据访问 → 行/受影响行数/计数，ORM → 实体或实体列表）。调用方需要强类型时用
     * {@link #invoke(InvocationRequest, Class)}。</p>
     *
     * <p>失败语义：协议内错误按各自契约抛（如 SOAP Fault → {@code SoapFaultException}），
     * 参数或能力不匹配抛 {@link IllegalArgumentException} / {@link UnsupportedOperationException}。</p>
     *
     * @param request 请求对象，不能为 null
     * @return 调用结果，可为 null（例如单行查询无命中）
     * @throws UnsupportedOperationException 当前实现不支持直接式调用
     */
    default Object invoke(InvocationRequest request) {
        throw unsupported("直接式调用（invoke）", "请改用 create(Class) 声明接口后调用");
    }

    /**
     * 同步执行一次直接式调用，并把结果收窄为指定类型。
     *
     * <p>结果类型不匹配时抛 {@link IllegalStateException} 而不是返回 null：
     * 类型不符说明调用方对协议结果的预期错了，静默 null 会把问题推迟到更远处。</p>
     *
     * @param request      请求对象，不能为 null
     * @param responseType 期望的结果类型，不能为 null
     * @param <R>          结果类型
     * @return 调用结果；上游无结果时返回 null
     * @throws IllegalArgumentException 结果类型为空
     * @throws IllegalStateException    实际结果不是期望类型
     */
    default <R> R invoke(InvocationRequest request, Class<R> responseType) {
        if (responseType == null) {
            throw new IllegalArgumentException("结果类型不能为空");
        }
        Object result = invoke(request);
        if (result == null) {
            return null;
        }
        if (!responseType.isInstance(result)) {
            throw new IllegalStateException("调用结果类型不匹配: 期望 " + responseType.getName()
                    + "，实际 " + result.getClass().getName());
        }
        return responseType.cast(result);
    }

    /**
     * 构造「当前实现不支持该能力」的异常。
     *
     * @param capability 不支持的能力名
     * @param alternative 替代做法提示
     * @return 异常实例
     */
    private UnsupportedOperationException unsupported(String capability, String alternative) {
        return new UnsupportedOperationException(getClass().getSimpleName() + " 不支持" + capability
                + "；" + alternative);
    }
}
