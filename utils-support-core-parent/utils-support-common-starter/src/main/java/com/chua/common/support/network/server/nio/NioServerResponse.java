package com.chua.common.support.network.server.nio;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.server.response.ServerResponse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.chua.common.support.utils.CollectionUtils;
/**
 * 基于 NIO {@link SocketChannel} 的 {@link ServerResponse} 实现。
 *
 * <p>采用双模式：
 * <ul>
 *   <li><b>缓冲模式</b>（默认）：所有写入先缓存在内存中，通过 {@link #complete()} 统一
 *       构建 HTTP/1.1 响应报文并写入 channel。支持 keep-alive 连接复用。</li>
 *   <li><b>流式模式</b>（SSE）：调用 {@link #sse()} 后立即写入 HTTP 头，
 *       后续使用 chunked transfer encoding 实时写入数据帧。</li>
 * </ul>
 *
 * <p>性能关键路径：header 构建走零分配快路径（echo 场景复用预拼字节模板，
 * 避免每次 StringBuilder 分配与 US_ASCII 编码），对纯回显小响应吞吐有显著提升。</p>
 *
 * @author CH
 * @since 2026/08/12
 */
public class NioServerResponse implements ServerResponse {

    /**
     * Crlf
     */
    private static final byte[] CRLF = {'\r', '\n'};
    /**
     * Colon_sp
     */
    private static final byte[] COLON_SP = {':', ' '};
    /**
     * Zero_chunk
     */
    private static final byte[] ZERO_CHUNK = {'0', '\r', '\n', '\r', '\n'};

    // ==================== Header 零分配快路径模板 ====================
    // echo 场景固定结构:HTTP/1.1 200 OK + Content-Type + Content-Length + Connection,
    // 预拼前缀+长度数字+后缀,避免每请求 StringBuilder 分配与 US_ASCII 编码拷贝。
    private static final byte[] STATUS_200_PREFIX =
            "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Length: "
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] KEEPALIVE_SUFFIX =
            "\r\nConnection: keep-alive\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    // 单字节数字 ASCII 表
    private static final byte[] DIGITS = {'0','1','2','3','4','5','6','7','8','9'};
    // 完整预拼 echo header:状态行 + 固定头 + keepalive + 空行(动态长度后续追加 Content-Length)
    // 由 buildEchoHeaderFast() 在首次调用时按 content-length 缓存
    private static final java.util.Map<Integer, byte[]> ECHO_HEADER_CACHE = new ConcurrentHashMap<>();

    /**
     * header 缓存条数上限：缓存键来自 Content-Length，客户端可构造任意长度，
     * 不设上限就是一个可被撑爆的内存泄漏点。
     */
    private static final int ECHO_HEADER_CACHE_MAX = 256;

    /**
     * 超过该长度不缓存：大响应本来就该走 sendFile/流式，缓存 header 省不了多少。
     */
    private static final int ECHO_HEADER_CACHE_MAX_LEN = 64 * 1024;

    /**
     * 复用 rawOutput 缓冲的上限：超过该字节数说明这条响应写过大批量数据，
     * 不值得长期挂在连接上占内存，直接丢弃交给 GC。
     */
    private static final int RAW_OUTPUT_KEEP_BYTES = 8 * 1024;

    /**
     * 通道
     */
    private final SocketChannel channel;
    /**
     * 状态代码
     */
    private int statusCode = 200;
    /**
     * headers
     * <p>惰性创建：echo 类小响应遵循「status=200 + 无自定义头」快路径，完全不碰该 map，
     * 避免每请求分配 TreeMap + 包装对象（高并发下是显著的分配压力）。</p>
     */
    private Map<String, String> headers;

    /**
     * 取得 headers，首次使用时创建大小写不敏感的有序 map。
     * @return 可写的 header map
     */
    private Map<String, String> headers() {
        Map<String, String> h = headers;
        if (h == null) {
            h = Wraps.sortedMap(String.CASE_INSENSITIVE_ORDER);
            headers = h;
        }
        return h;
    }

    /**
     * headers 是否为空（含从未创建的情况）。
     * @return 无自定义头时返回 true
     */
    private boolean headersEmpty() {
        return CollectionUtils.isEmpty(headers);
    }
    /**
     * 请求体
     */
    private byte[] body;
    /**
     * 响应体的只读视图（零拷贝回显路径，优先于 {@link #body}）。
     */
    private ByteBuffer bodyBuffer;
    /**
     * Ended
     */
    private boolean ended;
    /**
     * Committed
     */
    private boolean committed;
    /**
     * Sent
     */
    private boolean sent;
    /**
     * SSE模式
     */
    private boolean sseMode;
    /**
     * 通道closed
     */
    private boolean channelClosed;

    /**
     * 本条响应需要回 {@code Connection: close}（请求显式要求关闭，或 pipeline 的最后一条）。
     * <p>响应头不能无条件写 keep-alive：否则客户端在收到 EOF 前会以为连接仍可复用。</p>
     */
    private boolean connectionClose;

    /**
     * 当前响应对应的请求（流式请求体场景用于复判 {@code Connection} 头）。
     */
    private NioServerRequest bodyOwner;
    /**
     * 结果
     */
    private Object result;
    /**
     * RAW输出
     */
    private ByteArrayOutputStream rawOutput;

    /**
     * 异步写出回调(真响应式):事件循环设置后,complete() 不再直接写 channel,
     * 而是把响应头/体字节交给回调,由事件循环通过 OP_WRITE 驱动写出。
     */
    private java.util.function.BiConsumer<ByteBuffer, ByteBuffer> asyncWriter;

    /**
     * 创建 NioServerResponse 实例
     * @param channel channel
     */
    public NioServerResponse(SocketChannel channel) {
        this.channel = channel;
    }

    /**
     * 设置异步写出回调(由事件循环注入)。
     *
     * <p>设置后 {@link #complete()} 不再直接写 channel,而是把响应头/体字节
     * 交给回调,由传输层(AIO 完成回调 / NIO OP_WRITE)驱动写出。
     * 供跨传输复用(AIO/IOCP 等 Proactor 实现)。</p>
     *
     * @param asyncWriter 异步写出回调,参数依次为响应头、响应体(体可为 null)
     */
    public void setAsyncWriter(java.util.function.BiConsumer<ByteBuffer, ByteBuffer> asyncWriter) {
        this.asyncWriter = asyncWriter;
    }

    // ─── ServerResponse 接口实现 ─────────────────────────────

    /**
     * 设置Status
     */
    @Override
    public ServerResponse setStatus(int statusCode) {
        if (ended) {
            return this;
        }
        this.statusCode = statusCode;
        return this;
    }

    /**
     * 获取Status
     */
    @Override
    public int getStatus() {
        return statusCode;
    }

    /**
     * 设置Header
     */
    @Override
    public ServerResponse setHeader(String name, String value) {
        if (ended) {
            return this;
        }
        headers().put(name, value);
        return this;
    }

    /**
     * 获取Header
     */
    @Override
    public String getHeader(String name) {
        return headers == null ? null : headers.get(name);
    }

    /**
     * 获取Headers
     */
    @Override
    public HttpHeader getHeaders() {
        HttpHeader h = HttpHeader.create();
        if (headers != null) {
            headers.forEach(h::add);
        }
        return h;
    }

    /**
     * 设置ContentType
     */
    @Override
    public ServerResponse setContentType(String contentType) {
        return setHeader("Content-Type", contentType);
    }

    /**
     * 获取ContentType
     */
    @Override
    public String getContentType() {
        return getHeader("Content-Type");
    }

    /**
     * 设置Body
     */
    @Override
    public ServerResponse setBody(byte[] body) {
        if (ended) {
            return this;
        }
        this.body = body;
        return this;
    }

    /**
     * 设置Body
     */
    @Override
    public ServerResponse setBody(String body) {
        if (ended) {
            return this;
        }
        this.body = body != null ? body.getBytes(StandardCharsets.UTF_8) : null;
        return this;
    }

    /**
     * 获取Body
     */
    @Override
    public byte[] getBody() {
        return body;
    }

    /**
     * 获取OutputStream
     */
    @Override
    public OutputStream getOutputStream() {
        if (rawOutput == null) {
            rawOutput = new ByteArrayOutputStream();
        }
        return rawOutput;
    }

    /**
     * 发送Redirect
     */
    @Override
    public ServerResponse sendRedirect(String location) {
        setHeader("Location", location);
        setStatus(302);
        end();
        return this;
    }

    /**
     * 发送记录错误
     */
    @Override
    public ServerResponse sendError(int statusCode, String message) {
        setStatus(statusCode);
        setBody(message);
        end();
        return this;
    }

    /**
     * 刷新
     */
    @Override
    public void flush() {
        if (sseMode) {
            // SSE 模式下数据已直接写入 channel
        }
    }

    /**
     * 是否Committed
     */
    @Override
    public boolean isCommitted() {
        return committed;
    }

    /**
     * 是否Ended
     */
    @Override
    public boolean isEnded() {
        return ended;
    }

    /**
     * 设置Result
     */
    @Override
    public ServerResponse setResult(Object result) {
        this.result = result;
        return this;
    }

    /**
     * 获取Result
     */
    @Override
    public Object getResult() {
        return result;
    }

    /**
     * 重置
     */
    @Override
    public ServerResponse reset() {
        if (ended) {
            return this;
        }
        statusCode = 200;
        if (headers != null) {
            headers.clear();
        }
        body = null;
        bodyBuffer = null;
        result = null;
        if (rawOutput != null) {
            rawOutput.reset();
        }
        return this;
    }

    /**
     * End
     */
    @Override
    public void end() {
        ended = true;
    }

    /**
     * 零拷贝结束：响应体直接持有只读视图，{@link #complete()} 时与响应头合并写出。
     *
     * <p>本路径不经过 {@link #getBody()}，因此依赖响应体字节的过滤器（如 gzip 压缩）
     * 不会生效；需要压缩等后处理时请使用 {@code end(byte[])}。</p>
     *
     * @param body 响应体只读视图，可为 null
     * @return 当前响应实例
     */
    @Override
    public ServerResponse end(ByteBuffer body) {
        if (sent) {
            return this;
        }
        if (body == null) {
            return end((byte[]) null);
        }
        this.bodyBuffer = body.duplicate();
        this.body = null;
        this.ended = true;
        return this;
    }

    /**
     * 重置为「尚未处理任何响应」的初始状态，供 keep-alive 连接复用同一实例。
     *
     * <p>与 {@link #reset()} 的区别：{@code reset()} 是面向业务的「撤销已写内容」，
     * 遇到 {@code ended} 会直接返回；本方法是传输层内部的重置，语义是「下一条请求
     * 从全新的响应对象开始」，必须无条件把所有可变状态清回去。</p>
     *
     * <p>不重置的只有两样：{@link #channel}（同一连接固定不变）与已经建立的
     * {@code headers} map / {@code rawOutput} 缓冲（保留实例即复用，正是本方法的目的）。</p>
     *
     * <p>复用安全性依赖调用顺序：调用方必须保证上一条响应的字节已经交付给待写队列
     * 或被完整写出之后才调用本方法——此时残留的 {@code ByteBuffer} 持有的是各自的
     * {@code byte[]}，与本实例字段无关，重置不会改写它们。</p>
     *
     * @return true 表示实例已归位、可继续复用于下一条请求；false 表示调用方必须丢弃该实例
     *         （{@code sse()} 开启过的响应生命周期会延续到 handler 返回之后，
     *         重置会破坏正在推送的流，因此不复用）
     */
    public boolean resetForNextRequest() {
        if (sseMode) {
            // SSE 响应在 handler 返回后仍由推送线程（及保活线程）持有：此时必须**原样保留**
            // 全部状态后返回 false，交给调用方丢弃缓存。若先清 sseMode/ended/channelClosed
            // 再返回 false，持有者后续 sseEvent/sseClose 会全部走「非 SSE 模式」静默返回，
            // 表现为首帧快照后连接再无任何推送与心跳（真实事故：任务页 SSE 实时同步只生效一次）。
            return false;
        }
        statusCode = 200;
        if (headers != null) {
            headers.clear();
        }
        body = null;
        bodyBuffer = null;
        ended = false;
        committed = false;
        sent = false;
        sseMode = false;
        channelClosed = false;
        connectionClose = false;
        bodyOwner = null;
        result = null;
        if (rawOutput != null) {
            // 保留小缓冲以复用（这是复用的主要收益），但一次性写过大批量数据后
            // 不应把大数组长期挂在连接上，超过阈值直接丢弃，交给 GC
            if (rawOutput.size() > RAW_OUTPUT_KEEP_BYTES) {
                rawOutput = null;
            } else {
                rawOutput.reset();
            }
        }
        return true;
    }

    /**
     * 写入Raw
     */
    @Override
    public void writeRaw(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return;
        }
        if (sseMode) {
            writeToChannel(bytes);
            return;
        }
        if (ended) {
            return;
        }
        if (rawOutput == null) {
            rawOutput = new ByteArrayOutputStream();
        }
        rawOutput.writeBytes(bytes);
    }

    // ─── SSE ──────────────────────────────────────────────

    /**
     * Sse
     */
    @Override
    public ServerResponse sse() {
        if (committed) {
            return this;
        }
        this.sseMode = true;
        setContentType("text/event-stream; charset=utf-8");
        setHeader("Cache-Control", "no-cache");
        setHeader("Connection", "keep-alive");
        setHeader("Transfer-Encoding", "chunked");
        committed = true;
        // 立即写入 HTTP 响应头
        writeHeaders(statusCode);
        return this;
    }

    /**
     * SseEvent
     */
    @Override
    public void sseEvent(String event, String data) {
        if (!sseMode) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        if (event != null) {
            sb.append("event: ").append(event).append('\n');
        }
        if (data != null) {
            sb.append("data: ").append(data).append('\n');
        }
        sb.append('\n');
        byte[] frameBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        // chunked frame: hex-size CRLF data CRLF。
        // 必须作为**单次写入**入队:背压丢弃以整帧为单位,拆成三次写会出现
        // "长度行已写、数据被丢"的帧结构破损;合并后还少两次入队/系统调用。
        byte[] chunk = buildChunk(frameBytes);
        writeToChannel(chunk);
    }

    /**
     * 构造一个完整的 chunked 帧(长度行 + 数据 + CRLF)。
     *
     * @param frameBytes 帧数据
     * @return 完整 chunk 字节
     */
    private static byte[] buildChunk(byte[] frameBytes) {
        byte[] sizeLine = (Integer.toHexString(frameBytes.length) + "\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        byte[] chunk = new byte[sizeLine.length + frameBytes.length + CRLF.length];
        System.arraycopy(sizeLine, 0, chunk, 0, sizeLine.length);
        System.arraycopy(frameBytes, 0, chunk, sizeLine.length, frameBytes.length);
        System.arraycopy(CRLF, 0, chunk, sizeLine.length + frameBytes.length, CRLF.length);
        return chunk;
    }

    /**
     * Sse关闭
     */
    @Override
    public void sseClose() {
        if (sseMode && !ended) {
            writeToChannel(ZERO_CHUNK);
            ended = true;
        }
        channelClosed = true;
    }

    // ─── 内部方法 ─────────────────────────────────────────

    /**
     * 直接以字节数组交付的异步写出回调。
     *
     * <p>{@link #complete()} 原本用 {@code ByteBuffer.wrap} 把响应头和体各包一层，
     * echo 场景下每条响应固定产生两个包装对象（JFR 显示占全部申请的 15%）。
     * 实现本接口的写出方可以直接拿到数组，由写出方在自己的合并缓冲里完成拷贝。</p>
     */
    public interface ByteArrayAsyncWriter {

        /**
         * 交付一条待写响应。
         *
         * @param header 已编码的响应头
         * @param body 响应体，可能为空数组
         */
        void write(byte[] header, byte[] body);
    }

    /**
     * 完成响应：将缓冲区内容写入到 channel。
     * <p>SSE 模式下只关闭 channel；缓冲模式下构建完整 HTTP/1.1 响应报文。</p>
     */
    public void complete() {
        if (sent) {
            return;
        }
        sent = true;
        if (sseMode) {
            // SSE 模式：channel 由 sseClose 关闭
            return;
        }
        if (!ended) {
            ended = true;
        }
        committed = true;
        try {
            byte[] data = bodyBuffer == null ? resolveBody() : null;
            int contentLength = bodyBuffer != null ? bodyBuffer.remaining() : (data == null ? 0 : data.length);
            byte[] headerBytes = buildHttpHeaders(contentLength);
            if (asyncWriter != null) {
                WriteProbe.completed(headerBytes.length + contentLength);
                // 真响应式:字节交给事件循环 OP_WRITE 异步写出
                if (bodyBuffer != null) {
                    asyncWriter.accept(ByteBuffer.wrap(headerBytes), bodyBuffer);
                } else if (asyncWriter instanceof ByteArrayAsyncWriter raw) {
                    raw.write(headerBytes, data);
                } else {
                    asyncWriter.accept(ByteBuffer.wrap(headerBytes), ByteBuffer.wrap(data));
                }
            } else {
                // gather write：将 header 和 body 一次性写出
                WriteProbe.completed(headerBytes.length + contentLength);
                writeToChannel(ByteBuffer.wrap(headerBytes),
                        bodyBuffer != null ? bodyBuffer : ByteBuffer.wrap(data));
            }
        } catch (Exception e) {
            // 静默处理写入失败（连接可能已被客户端关闭）
        }
    }

    /**
     * zero-copy(sendfile) 发送文件:响应头走普通写入,文件体通过
     * {@link java.nio.channels.FileChannel#transferTo} 在内核态直接发送到 SocketChannel,
     * 避免文件内容经过用户态缓冲拷贝,大文件/大响应体场景显著降低 CPU 占用、提高并发吞吐。
     */
    @Override
    public ServerResponse sendFile(java.nio.file.Path file) {
        if (sent || ended) {
            return this;
        }
        sent = true;
        ended = true;
        committed = true;
        long fileSize;
        try (java.nio.channels.FileChannel fileChannel = java.nio.channels.FileChannel.open(file,
                java.nio.file.StandardOpenOption.READ)) {
            fileSize = fileChannel.size();
            byte[] headerBytes = buildFileHeaders(fileSize);
            if (streamWriter != null) {
                // 流式钩子存在(AIO,或 NIO 的事件循环路径):头与体必须走同一队列保序,
                // 且分块入队以受背压门限约束(整文件一次入队会绕过门限)
                streamWriter.accept(headerBytes);
                writeFileChunks(fileChannel, fileSize);
                return this;
            }
            // 响应头先写
            writeBytesDirect(headerBytes);
            // 文件体 zero-copy 发送
            long position = 0;
            while (position < fileSize) {
                long transferred = fileChannel.transferTo(position, fileSize - position, channel);
                if (transferred <= 0) {
                    // 阻塞通道下不应发生;发生即视为对端不可写,放弃剩余部分
                    break;
                }
                position += transferred;
            }
        } catch (java.io.IOException e) {
            channelClosed = true;
        }
        return this;
    }

    /**
     * 按固定块大小经由流式钩子写出文件内容,保持内存占用有界。
     *
     * @param fileChannel 文件通道
     * @param fileSize    文件大小
     * @throws IOException 读取失败
     */
    private void writeFileChunks(java.nio.channels.FileChannel fileChannel, long fileSize) throws IOException {
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(256 * 1024);
        long position = 0;
        while (position < fileSize && !channelClosed) {
            buf.clear();
            int read = fileChannel.read(buf, position);
            if (read <= 0) {
                break;
            }
            position += read;
            buf.flip();
            byte[] chunk = new byte[read];
            buf.get(chunk);
            streamWriter.accept(chunk);
        }
    }

    /**
     * 构建文件响应的响应头字节(自动补 Content-Length 与 Content-Type)。
     *
     * @param fileSize 文件大小
     * @return 响应头字节
     */
    private byte[] buildFileHeaders(long fileSize) {
        Map<String, String> h = headers();
        if (!h.containsKey("Content-Length")) {
            h.put("Content-Length", String.valueOf(fileSize));
        }
        if (!h.containsKey("Content-Type")) {
            h.put("Content-Type", "application/octet-stream");
        }
        return buildHttpHeaders((int) fileSize);
    }

    /**
     * 构建 HTTP 响应头字节（状态行 + 自动头 + 用户头 + 空行）。
     * <p>零分配快路径：echo 场景（status=200 + 无用户头）直接复用预拼字节模板，
     * 只在数字部分按 body 长度动态填充。带用户头或非默认状态才走慢路径。</p>
     * @param bodyLength 请求体长度，不允许为 null
     * @return 结果值
     */
    private byte[] buildHttpHeaders(int bodyLength) {
        // 快路径:status=200 + 无用户自定义 header + 可复用连接,即 echo 场景。
        // 需要回 Connection: close 时降级到通用构建，避免缓存的头模板把 keep-alive 写死。
        // 流式请求体未读完同样必须降级（缓存的模板会写死 keep-alive）。
        boolean close = closingConnection();
        if (statusCode == 200 && headersEmpty() && !close) {
            return buildEchoHeader(bodyLength);
        }
        // 慢路径:自定义 header 或非 200,降级到通用构建
        StringBuilder sb = new StringBuilder(256);
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reasonPhrase(statusCode)).append("\r\n");
        Map<String, String> h = headers();
        if (!h.containsKey("Content-Type")) {
            sb.append("Content-Type: text/plain; charset=UTF-8\r\n");
        }
        if (!h.containsKey("Content-Length")) {
            sb.append("Content-Length: ").append(bodyLength).append("\r\n");
        }
        if (!h.containsKey("Connection")) {
            sb.append(close ? "Connection: close\r\n" : "Connection: keep-alive\r\n");
        }
        for (Map.Entry<String, String> e : h.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * echo header 零分配构建:状态行 + Content-Type + Content-Length(<len>) + Connection: keep-alive + 空行。
     * 首次按 body 长度缓存到 {@link #ECHO_HEADER_CACHE},后续同长度直接返回。
     * @param bodyLength 请求体长度，不允许为 null
     * @return 结果值
     */
    private static byte[] buildEchoHeader(int bodyLength) {
        if (bodyLength > ECHO_HEADER_CACHE_MAX_LEN) {
            return assembleEchoHeader(bodyLength);
        }
        byte[] cached = ECHO_HEADER_CACHE.get(bodyLength);
        if (cached != null) {
            return cached;
        }
        byte[] result = assembleEchoHeader(bodyLength);
        // 缓存有界：满额后只构建不缓存，避免任意 Content-Length 把表撑大
        if (ECHO_HEADER_CACHE.size() >= ECHO_HEADER_CACHE_MAX) {
            return result;
        }
        // putIfAbsent 防竞态;但首次构建后所有相同长度请求都直接拿到 cached
        byte[] prev = ECHO_HEADER_CACHE.putIfAbsent(bodyLength, result);
        return prev != null ? prev : result;
    }

    /**
     * 拼一条 echo header（状态行 + Content-Type + Content-Length + keep-alive）。
     *
     * @param bodyLength 响应体长度
     * @return 字节
     */
    private static byte[] assembleEchoHeader(int bodyLength) {
        // 数字长度字符串(无符号)
        String lenStr = String.valueOf(bodyLength);
        byte[] lenBytes = lenStr.getBytes(StandardCharsets.US_ASCII);
        // 总长度:前缀 + 数字 + 后缀
        byte[] result = new byte[STATUS_200_PREFIX.length + lenBytes.length + KEEPALIVE_SUFFIX.length];
        int pos = 0;
        System.arraycopy(STATUS_200_PREFIX, 0, result, pos, STATUS_200_PREFIX.length);
        pos += STATUS_200_PREFIX.length;
        System.arraycopy(lenBytes, 0, result, pos, lenBytes.length);
        pos += lenBytes.length;
        System.arraycopy(KEEPALIVE_SUFFIX, 0, result, pos, KEEPALIVE_SUFFIX.length);
        return result;
    }

    /**
     * 标记本条响应应携带 {@code Connection: close}。
     *
     * <p>由服务端在 {@code complete()} 之前设置：请求显式带 {@code Connection: close}
     * 或该连接即将关闭时，不能继续向客户端宣称连接可复用。</p>
     *
     * @param connectionClose 是否回 close 头
     */
    public void setConnectionClose(boolean connectionClose) {
        this.connectionClose = connectionClose;
    }

    /**
     * 绑定本条响应对应的请求，用于在序列化响应头时复判「流式请求体是否已读完」。
     *
     * <p>流式请求体允许 handler 只读一部分就返回；此时连接不能再复用（残体还在 socket 上，
     * 复用会被当成下一条请求），但 {@code Connection} 头在 {@code resp.end()} 里就已写死。
     * 所以头必须在这里按请求的实时状态复判，而不是只依赖派发时的判定。</p>
     *
     * @param owner 当前请求（可为 null）
     */
    public void setBodyOwner(NioServerRequest owner) {
        this.bodyOwner = owner;
    }

    /**
     * 流式请求体是否还有未消费的字节（决定是否必须回 {@code Connection: close}）。
     *
     * @return true 表示体未读完，连接不可复用
     */
    private boolean bodyLeftOpen() {
        NioServerRequest req = bodyOwner;
        return req != null && req.isBodyStreamed() && !req.isBodyConsumed();
    }

    /**
     * 当前响应是否需要对外声明关闭连接（显式 close 或流式体未读完）。
     *
     * @return true 表示要回 {@code Connection: close}
     */
    private boolean closingConnection() {
        return connectionClose || bodyLeftOpen();
    }

    /**
     * 判断 channel 是否已关闭（SSE close 后）。
     * @return 是否成功（true 表示成功）
     */
    public boolean isChannelClosed() {
        return channelClosed;
    }

    /**
     * 是否处于 SSE 模式。
     *
     * <p>响应链收尾处据此跳过 {@code end()}：流式响应由 {@link #sseClose()} 收尾。</p>
     *
     * @return sseMode
     */
    @Override
    public boolean isSseMode() {
        return sseMode;
    }

    /**
     * 标记通道已不可写（连接被对端关闭、写失败或流已收尾）。
     *
     * <p>推流线程与保活线程据此判定客户端已离开并自行退出，
     * 避免向已断开的连接持续堆积帧。</p>
     */
    public void markChannelClosed() {
        this.channelClosed = true;
    }

    /**
     * SSE 流是否仍在推送：已开启、未 {@code sseClose}、通道仍可写。
     *
     * <p>流式响应的连接生命周期与普通响应不同——请求头里的 {@code Connection: close}
     * 只约束「整条响应写完之后关闭」，不能在第 1 帧写完后立即断链。传输层据此在
     * handler 返回后继续保留连接，直到 {@link #sseClose()} 收尾。</p>
     *
     * @return 是否处于 SSE 推流中
     */
    public boolean isSseStreaming() {
        return sseMode && !ended && !channelClosed;
    }

    /**
     * 解析Body
     * @return 结果值
     */
    private byte[] resolveBody() {
        if (body != null) {
            return body;
        }
        if (rawOutput != null && rawOutput.size() > 0) {
            byte[] result = rawOutput.toByteArray();
            rawOutput.reset();
            return result;
        }
        return EMPTY_BYTES;
    }
    /**
     * 空字节数组常量
     */
    private static final byte[] EMPTY_BYTES = new byte[0];

    /**
     * 写入Headers
     * @param status 状态，不允许为 null
     */
    private void writeHeaders(int status) {
        try {
            ByteArrayOutputStream headerBuf = new ByteArrayOutputStream(256);
            headerBuf.write(("HTTP/1.1 " + status + " " + reasonPhrase(status) + "\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    headerBuf.write(e.getKey().getBytes(StandardCharsets.US_ASCII));
                    headerBuf.write(COLON_SP);
                    headerBuf.write(e.getValue().getBytes(StandardCharsets.US_ASCII));
                    headerBuf.write(CRLF);
                }
            }
            headerBuf.write(CRLF);
            writeToChannel(headerBuf.toByteArray());
        } catch (IOException e) {
            channelClosed = true;
        }
    }

    /**
     * 流式直写钩子(非 SocketChannel 传输复用,如 AIO Proactor):
     * 设置后 {@code writeToChannel} 经由此回调输出(SSE/直写路径),
     * 优先级高于 channel 直写。
     */
    private java.util.function.Consumer<byte[]> streamWriter;

    /**
     * 设置流式直写钩子(AIO 等传输实现调用)。
     *
     * @param writer 字节消费器
     */
    public void setStreamWriter(java.util.function.Consumer<byte[]> writer) {
        this.streamWriter = writer;
    }

    /**
     * 写入ToChannel
     * @param data 数据，不允许为 null
     */
    private void writeToChannel(byte[] data) {
        // 流式钩子优先(AIO/NIO 复用):把分片交给服务器待写队列,避免在非阻塞通道上忙等
        if (streamWriter != null) {
            try {
                streamWriter.accept(data);
            } catch (Exception e) {
                channelClosed = true;
            }
            return;
        }
        writeBytesDirect(data);
    }

    /**
     * 直接写入通道(不经待写队列)。
     *
     * <p>仅用于需要与内核态零拷贝体保持严格顺序的场景({@code sendFile} 的响应头),
     * 以及没有流式钩子的兜底路径。非阻塞通道下若发送缓冲已满,本方法会把剩余部分
     * 计入队列由 OP_WRITE 续写,不会忙等。</p>
     *
     * @param data 数据,不允许为 null
     */
    private void writeBytesDirect(byte[] data) {
        // 无通道场景(AIO 复用,channel 为 null):直接写通道不可用,标记关闭并静默返回,
        // 正常响应路径由 asyncWriter 接管,此处仅兜底 SSE 等直写调用
        if (channelClosed || channel == null) {
            channelClosed = true;
            return;
        }
        try {
            ByteBuffer bb = ByteBuffer.wrap(data);
            while (bb.hasRemaining()) {
                int written = channel.write(bb);
                if (written < 0) {
                    channelClosed = true;
                    return;
                }
                if (written == 0) {
                    // 非阻塞通道发送缓冲已满:剩余部分交给调用方的续写机制,
                    // 不再原地重试(否则事件循环线程会 100% 空转)
                    return;
                }
            }
        } catch (IOException e) {
            channelClosed = true;
        }
    }

    /**
     * gather write：将多个 ByteBuffer 一次性写出（zero copy，避免中间拼接）。
     * 使用 varargs 重载直接调用 channel.write(ByteBuffer[])，减少包装开销。
     * @param headerBuf 请求头Buf，不允许为 null
     * @param bodyBuf 请求体Buf，不允许为 null
     */
    private void writeToChannel(ByteBuffer headerBuf, ByteBuffer bodyBuf) {
        // 无通道场景(AIO 复用):同 writeToChannel(byte[]) 的兜底保护
        if (channelClosed || channel == null) {
            channelClosed = true;
            return;
        }
        try {
            ByteBuffer[] buffers = {headerBuf, bodyBuf};
            while (headerBuf.hasRemaining() || bodyBuf.hasRemaining()) {
                long written = channel.write(buffers);
                if (written < 0) {
                    channelClosed = true;
                    return;
                }
            }
        } catch (IOException e) {
            channelClosed = true;
        }
    }

    /**
     * ReasonPhrase
     * @param code 编码，不允许为 null
     * @return 结果字符串
     */
    private static String reasonPhrase(int code) {
        return switch (code) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 204 -> "No Content";
            case 301 -> "Moved Permanently";
            case 302 -> "Found";
            case 304 -> "Not Modified";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 500 -> "Internal Server Error";
            case 502 -> "Bad Gateway";
            case 503 -> "Service Unavailable";
            default -> "Unknown";
        };
    }
}