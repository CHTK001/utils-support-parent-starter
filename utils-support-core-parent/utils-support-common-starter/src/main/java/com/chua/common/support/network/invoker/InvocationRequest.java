package com.chua.common.support.network.invoker;

/**
 * 直接式调用的请求标记契约。
 *
 * <p>{@link Invoker#invoke(InvocationRequest)} 只接受本契约的实现，各协议用各自的
 * 请求类型表达「要调用什么」：</p>
 * <ul>
 *   <li>SOAP — {@code SoapRequest}（动作、Header 块、Body）</li>
 *   <li>HTTP — {@code HttpCall}（方法、地址、头、体、超时）</li>
 *   <li>数据访问引擎 — {@link com.chua.common.support.lang.datasource.engine.SqlInvocation}
 *       （执行 / 查询 / 计数等 SQL 原语）</li>
 * </ul>
 *
 * <p><b>为什么不统一成一个「万能请求」</b>：把地址、SQL、实体、SOAP 信封塞进同一个
 * 结构，每个协议都会有一半字段无意义，调用方也无法从类型上判断哪个实现能接这个请求。
 * 标记契约只负责回答「这是一次调用请求」，具体形状由协议自己定义，能力探测走
 * {@link Invoker#supports(InvocationRequest)}。</p>
 *
 * @author CH
 * @since 4.0.0.56
 * @see Invoker#invoke(InvocationRequest)
 */
public interface InvocationRequest {
}
