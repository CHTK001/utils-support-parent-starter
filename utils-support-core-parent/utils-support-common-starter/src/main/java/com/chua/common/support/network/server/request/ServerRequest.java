package com.chua.common.support.network.server.request;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;
import java.util.Map;
/**
 * 服务器请求抽象，封装 HTTP 或自定义协议的请求数据。
 * <p>
 * 提供对请求行、请求头、请求体、参数、属性等元素的统一访问接口。
 *
 * @author CH
 * @since 4.0.0.42
 */
public interface ServerRequest {
    /**
     * 请求属性名：改写后的路径。
     *
     * <p>{@code RequestRewriteServerFilter} 用它发布改写意图；不支持就地改写路径的实现，
     * 下游要用 {@link #getResolvedPath()} 取生效路径（而不是裸 {@link #getPath()}）。</p>
     */
    String ATTR_REWRITTEN_PATH = "_rewrittenPath";

    /**
     * 获取 Uri。
     *
     * @return 完整 URI，包含路径和查询参数
     */
    String getUri();
    /**
     * 获取 Path。
     *
     * @return 请求路径，不含查询参数
     */
    String getPath();

    /**
     * 改写请求路径（默认实现只发布属性，不改变 {@link #getPath()}）。
     *
     * <p>能在解析阶段就地改写路径的实现（如 NIO/AIO 共用请求）必须覆写本方法，
     * 让后续过滤器、路由与访问日志都看到新路径；只支持属性传递的实现则由
     * {@link #getResolvedPath()} 兜底。空值忽略，不允许把路径改没。</p>
     *
     * @param path 新路径
     */
    default void setPath(String path) {
        if (path != null && !path.isEmpty()) {
            setAttribute(ATTR_REWRITTEN_PATH, path);
        }
    }

    /**
     * 取「实际生效的路径」：有改写就用改写值，否则用原始 {@link #getPath()}。
     *
     * <p>过滤器（如 mock 的规则匹配）一律用本方法，别直接读 {@link #getPath()}，
     * 否则 request-rewrite 会变成只写属性没人读的死端。</p>
     *
     * @return 生效路径
     */
    default String getResolvedPath() {
        Object rewritten = getAttribute(ATTR_REWRITTEN_PATH);
        if (rewritten instanceof String text && !text.isEmpty()) {
            return text;
        }
        return getPath();
    }
    /**
     * 获取 Method。
     *
     * @return HTTP 请求方法（GET、POST 等）
     */
    HttpMethod getMethod();
    /**
     * 获取 Header。
     *
     * @param name 请求头名称
     * @return 请求头值，不存在返回 null
     */
    String getHeader(String name);
    /**
     * 获取 Headers。
     *
     * @return 所有请求头
     */
    HttpHeader getHeaders();
    /**
     * 获取 HTTP 协议版本。
     *
     * <p>默认返回 {@code HTTP/1.1}。非 HTTP 协议或无法获取版本的实现可保持默认；
     * HTTP 传输实现应在解析请求行时覆写为真实版本，供求连接复用等语义判定使用。</p>
     *
     * @return 协议版本字符串
     * @since 4.0.0.55
     */
    default String getHttpVersion() {
        return "HTTP/1.1";
    }
    /**
     * 判断当前请求是否希望复用连接（Keep-Alive）。
     *
     * <p>默认按协议语义从 {@code Connection} 头与 HTTP 版本推导，任意传输实现都可用。
     * 传输层若在解析期已算出该结论，应覆写本方法直接返回缓存值——服务端在写出响应前
     * 每请求都要判定一次，重复做头查找与 token 扫描是热路径上的纯开销。</p>
     *
     * @return true 表示客户端允许保持长连接
     * @since 4.0.0.55
     */
    default boolean isKeepAlivePreferred() {
        return RequestHeaderSupport.isKeepAlivePreferred(this);
    }
    /**
     * 判断当前请求是否为 WebSocket 升级请求。
     *
     * <p>默认按 RFC 6455 从 {@code Upgrade}/{@code Connection} 头推导。传输实现可覆写为
     * 解析期缓存的标志，避免每个请求都做一次头查找。</p>
     *
     * @return true 表示是 WebSocket 升级请求
     * @since 4.0.0.55
     */
    default boolean isWebSocketUpgrade() {
        return RequestHeaderSupport.isWebSocketUpgrade(this);
    }
    /**
     * 获取 Params。
     *
     * @return 查询参数 Map
     */
    Map<String, String> getParams();
    /**
     * 获取 Param。
     *
     * @param name 参数名
     * @return 参数值，不存在返回 null
     */
    String getParam(String name);
    /**
     * 获取 ContentType。
     *
     * @return Content-Type 头值
     */
    String getContentType();
    /**
     * 获取 ContentLength。
     *
     * @return 请求体长度，-1 表示未知
     */
    long getContentLength();
    /**
     * 获取 Body。
     *
     * @return 请求体字节数组
     */
    byte[] getBody();
    /**
     * 获取 Body 的只读视图，用于需要零拷贝处理请求体的场景。
     *
     * <p>默认实现返回 {@code null}，表示当前传输实现不提供视图；调用方必须回退到
     * {@link #getBody()}。视图只在本次请求处理期间有效：Keep-Alive 复用同一连接的
     * 请求实例后，视图指向的底层缓冲会被覆盖。需要长期持有或跨线程使用时必须复制。</p>
     *
     * @return 只读视图；不支持时返回 null
     * @since 4.0.0.51
     */
    default java.nio.ByteBuffer getBodyView() {
        return null;
    }
    /**
     * 获取 BodyString。
     *
     * @return 请求体字符串（UTF-8 编码）
     */
    String getBodyString();
    /**
     * 获取 InputStream。
     *
     * @return 请求体输入流
     */
    InputStream getInputStream();

    /**
     * 获取请求体流（流式读取，**只读一次**）。
     *
     * <p>默认实现即「全量流」——底层已经把体物化成 {@code byte[]}，这里只是把它包成流，
     * 语义与 {@link #getInputStream()} 一致、零行为变化。当实现启用流式请求体
     * （{@code ServerSetting#streamBody} 且体超过阈值）时，本方法返回真正边收边读的流，
     * 此时 {@link #isBodyStreamed()} 为 true，{@link #getBody()} 不可再用。</p>
     *
     * <p>契约：流只在 handler 执行期间有效；消费完并 {@code close()} 后连接可继续
     * keep-alive；未读完就返回或关闭时，服务器会丢弃剩余体并关闭连接。</p>
     *
     * @return 请求体流
     */
    default InputStream getBodyStream() {
        return getInputStream();
    }

    /**
     * 请求体是否走流式（此时 {@link #getBody()} 不可用）。
     *
     * @return true 表示流式
     */
    default boolean isBodyStreamed() {
        return false;
    }
    /**
     * 获取 RemoteAddress。
     *
     * @return 客户端地址
     */
    String getRemoteAddress();
    /**
     * 获取 RemotePort。
     *
     * @return 客户端端口
     */
    int getRemotePort();
    /**
     * 获取所有请求属性（非请求参数，由 Filter 或框架设置）。
     *
     * @return 属性 Map
     */
    Map<String, Object> getAttributes();
    /**
     * 获取 Attribute。
     *
     * @param name 属性名
     * @return 属性值
     */
    Object getAttribute(String name);
    /**
     * 设置请求属性，用于在 Filter 之间传递数据。
     *
     * @param name  属性名
     * @param value 属性值
     */
    void setAttribute(String name, Object value);
    /**
     * 获取表单字段（仅 multipart/form-data 或 application/x-www-form-urlencoded 时有效）。
     *
     * @return 表单字段名到值的映射，不存在时返回空 Map
     */
    default Map<String, String> getFormData() {
        return Collections.emptyMap();
    }
    /**
     * 获取上传的文件列表（仅 multipart/form-data 时有效）。
     *
     * @return 上传文件列表，不存在时返回空 List
     */
    default List<FormFile> getFiles() {
        return Collections.emptyList();
    }
}
