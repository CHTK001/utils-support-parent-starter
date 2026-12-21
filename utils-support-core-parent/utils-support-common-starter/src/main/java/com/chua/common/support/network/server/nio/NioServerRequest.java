package com.chua.common.support.network.server.nio;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.network.http.HttpHeader;
import com.chua.common.support.network.http.HttpMethod;
import com.chua.common.support.network.server.request.FormFile;
import com.chua.common.support.network.server.request.MultipartParser;
import com.chua.common.support.network.server.request.RequestHeaderSupport;
import com.chua.common.support.network.server.request.ServerRequest;
import com.chua.common.support.spi.ServiceProvider;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.ToString;
import com.chua.common.support.utils.StringUtils;

/**
 * 非阻塞增量 HTTP 请求解析器(真响应式)。
 *
 * <p>不再阻塞读取 {@link SocketChannel};由事件循环在 OP_READ 就绪时
 * 将数据 {@link #feed(ByteBuffer)} 进来,内部状态机推进:
 * {@code REQUEST_LINE → HEADERS → BODY → COMPLETE}。</p>
 *
 * @author CH
 * <p>每次 feed 返回:1=完整请求解析完成;0=还需更多数据;-1=解析错误。</p>
 * @since 4.0.0.42
 */
@Slf4j
@ToString
public class NioServerRequest implements ServerRequest {


    /**
     * HTTP 请求增量解析状态机的状态枚举。
     *
     * <p>状态推进路径:
     * {@code REQUEST_LINE → HEADERS → BODY → COMPLETE}。
     * 每次调用 {@link #feed(ByteBuffer)} 时从当前状态继续消费数据,
     * 数据不足则停留在原状态等待下次 feed。</p>
     *
     * @author CH
     * @since 2026/08/12
     */
    public enum ParseState {
        /**
         * 请求行解析中:等待 "METHOD URI VERSION\r\n" 完整一行,
         * 解析出 method/uri/path/queryString/httpVersion 后进入 HEADERS
         */
        REQUEST_LINE,
        /**
         * 头部解析中:逐行读取请求头直到空行(\r\n),
         * 根据 Transfer-Encoding/Content-Length 决定进入 BODY 或直接 COMPLETE
         */
        HEADERS,
        /**
         * 请求体接收中:非 chunked 按 Content-Length 剩余字节数消费;
         * chunked 则逐 chunk 推进(读 chunk 头 → 读 chunk 体 → 消费尾部 CRLF)
         */
        BODY,
        /**
         * 解析完成:完整请求已就绪,可交由 handler 链处理;
         * Keep-Alive 场景经 {@link #resetForNextRequest()} 重置回 REQUEST_LINE
         */
        COMPLETE
    }

    /**
     * 通道(阻塞/非阻塞 NIO 场景使用;AIO 等无通道场景为 null,
     * 此时远端地址取 {@link #remoteAddress} 预存值)
     */
    private final SocketChannel channel;
    /**
     * 预存的远端地址:构造时一次性取出,避免热路径反复系统调用;
     * 无通道场景(AIO)必填,有通道场景可为 null
     */
    private final SocketAddress remoteAddress;
    /**
     * 最大值请求尺寸
     */
    private final long maxRequestSize;
    /**
     * 默认字符集
     */
    private final Charset defaultCharset;
    /**
     * Method
     */
    private String method;
    /**
     * getMethod() 的记忆化缓存。
     *
     * <p>getMethod() 在过滤器链、路由分发、访问日志等处每请求被调用 2~4 次，
     * 原实现每次都做 {@code toUpperCase()} 分配 + 枚举哈希查找；方法名每请求
     * 只解析一次且结果不可变，故缓存解析出的枚举值，并随 {@code method} 字段
     * 一同失效（请求行解析赋值与 {@link #resetForNextRequest()} 两处）。</p>
     */
    private HttpMethod methodCache;
    /**
     * WebSocket 升级判定缓存：-1 未计算、0 否、1 是。
     *
     * <p>每个请求在 worker 入口都要判定一次是否为升级请求；判定涉及
     * {@code Upgrade}/{@code Connection} 两次头查找。解析结果只依赖本次请求头，
     * 随 {@link #resetForNextRequest()} 失效，因此首次判定后缓存，后续读取只需一次字段读。</p>
     */
    private byte wsUpgradeCache = -1;
    /**
     * Keep-Alive 判定缓存：-1 未计算、0 否、1 是。
     *
     * <p>服务端写出响应前需要判断连接能否复用，判定要扫描 {@code Connection} 的
     * token 列表并比较 HTTP 版本；同一请求可能被判定多次，故缓存结果。</p>
     */
    private byte keepAliveCache = -1;
    /**
     * URI
     */
    private String uri;
    /**
     * 路径
     */
    private String path;
    /**
     * Query字符串
     */
    private String queryString;
    /**
     * HTTP版本
     */
    private String httpVersion = "HTTP/1.1";
    /**
     * headers - 使用 HashMap(忽略大小写通过 toLowerCase 保证)
     */
    private final java.util.Map<String, String> headers = Wraps.map(8);
    /**
     * 请求体
     */
    private byte[] body;
    /**
     * 请求体的只读视图（小请求体直接切片读缓冲，避免每请求分配 byte[]）。
     *
     * <p>只在本次请求处理期间有效：Keep-Alive 复用后读缓冲会被 compaction 覆盖。
     * {@link #getBody()} 被调用时仍会物化成独立 byte[]，保持既有语义。</p>
     */
    private ByteBuffer bodyView;
    /**
     * BUF
     */
    private ByteBuffer buf;
    /**
     * BUFHAS数据
     */
    private boolean bufHasData = true;
    /**
     * attributes（惰性创建：绝大多数请求不使用属性，避免每请求急切分配
     * ConcurrentHashMap；随 {@link #resetForNextRequest()} 置空）
     */
    private Map<String, Object> attributes;

    /**
     * 查询参数解析缓存（null 表示尚未解析；随 {@link #resetForNextRequest()} 失效）。
     *
     * <p>Keep-Alive 下同一实例跨请求复用，若直接把上一次的解析结果留下，
     * 第二个请求会读到第一个请求的参数——必须显式清空。</p>
     */
    private Map<String, String> paramsCache;

    /**
     * Content-Length 解析缓存（{@link Long#MIN_VALUE} 表示未解析；随重置失效）。
     * 避免多次 {@code getContentLength()} 重复查头 + parseLong（与 JDK 侧第三轮同口径）。
     */
    private long contentLengthCache = Long.MIN_VALUE;
    /**
     * 请求体字符集缓存（null 表示未解析；随重置失效）。{@link #resolveCharset()} 原实现
     * 每次 {@code getBodyString()} 都对 Content-Type 做 split + trim + forName 查找，
     * 同一请求的多次读取只付一次（与 Content-Length 缓存同口径）。
     */
    private Charset charsetCache;

    /**
     * 表单字段解析缓存（不可变副本，null 表示尚未解析；随 {@link #resetForNextRequest()} 失效，与 paramsCache 同口径）。
     */
    private Map<String, String> formDataCache;

    /**
     * 上传文件解析缓存（不可变列表，null 表示尚未解析；随 {@link #resetForNextRequest()} 失效）。
     * 含已读出的字节，跨请求复用同一实例时必须清空，否则会把上一个请求的文件带到下一个请求。
     */
    private List<FormFile> filesCache;

    /**
     * 头部行解析结果:空行,头部结束。
     */
    private static final int HEADER_END = 1;

    /**
     * 头部行解析结果:已消费一个头部行。
     */
    private static final int HEADER_PARSED = 0;

    /**
     * 头部名转小写用的复用缓冲(单连接单线程 feed,复用安全)。
     */
    private byte[] scratchBuf;

    // ==================== 增量解析状态机 ====================

    /**
     * 当前解析状态
     */
    private ParseState parseState = ParseState.REQUEST_LINE;
    /**
     * 请求体剩余需读取字节数(非 chunked)
     */
    private int bodyRemaining = 0;
    /**
     * 是否 chunked 编码
     */
    private boolean chunked = false;
    /**
     * chunked:当前 chunk 剩余字节
     */
    private int chunkRemaining = 0;
    /**
     * chunked:是否正在读 chunk 头部行
     */
    private boolean chunkHeaderPending = false;
    /**
     * chunked:body 已填充字节数。
     *
     * <p>{@link #body} 在 chunked 路径作为「容量数组」按几何级数扩容，
     * 实际内容长度记录在此；终止 chunk 处裁剪回精确长度。</p>
     */
    private int bodyLength = 0;

    /**
     * 创建 NioServerRequest 实例(NIO 场景,远端地址从 channel 动态获取)
     * @param channel channel
     * @param maxRequestSize 最大值请求大小，不允许为 null
     * @param charset 字符集，不允许为 null
     */
    public NioServerRequest(SocketChannel channel, long maxRequestSize, String charset) {
        this.channel = channel;
        this.remoteAddress = null;
        this.maxRequestSize = maxRequestSize;
        this.defaultCharset = Charset.forName(charset);
    }

    /**
     * 创建 NioServerRequest 实例(NIO 场景,字符集直传重载:调用方已持有
     * {@link Charset} 时免去每连接 {@link Charset#forName} 查找)。
     *
     * @param channel        通道
     * @param maxRequestSize 最大值请求大小，不允许为 null
     * @param charset        字符集，不允许为 null
     */
    public NioServerRequest(SocketChannel channel, long maxRequestSize, Charset charset) {
        this.channel = channel;
        this.remoteAddress = null;
        this.maxRequestSize = maxRequestSize;
        this.defaultCharset = charset;
    }

    /**
     * 创建 NioServerRequest 实例(传输无关场景:AIO/IOCP 等无 {@link SocketChannel} 的实现,
     * 解析状态机与 NIO 完全共用,仅远端地址由调用方在连接建立时预存传入)
     *
     * @param remoteAddress  远端地址(连接建立时预存,可为 null 表示未知)
     * @param maxRequestSize 最大请求体尺寸(字节)
     * @param charset        默认字符集名称
     */
    public NioServerRequest(SocketAddress remoteAddress, long maxRequestSize, String charset) {
        this.channel = null;
        this.remoteAddress = remoteAddress;
        this.maxRequestSize = maxRequestSize;
        this.defaultCharset = Charset.forName(charset);
    }

    /**
     * 创建 NioServerRequest 实例(传输无关场景,字符集直传重载:调用方已持有
     * {@link Charset} 时免去每连接 {@link Charset#forName} 查找)。
     *
     * @param remoteAddress  远端地址(连接建立时预存,可为 null 表示未知)
     * @param maxRequestSize 最大请求体尺寸(字节)
     * @param charset        默认字符集
     */
    public NioServerRequest(SocketAddress remoteAddress, long maxRequestSize, Charset charset) {
        this.channel = null;
        this.remoteAddress = remoteAddress;
        this.maxRequestSize = maxRequestSize;
        this.defaultCharset = charset;
    }

    /**
     * 是否可在 socket 读缓冲里原地解析。
     *
     * <p>条件：处于请求起点（{@link ParseState#REQUEST_LINE}）、行缓冲无残留、
     * 目标为堆缓冲（解析器的行解析依赖 {@code array()}）。满足时 {@link #feedInPlace(ByteBuffer)}
     * 可省掉「socket 读缓冲 → 行缓冲」的一次整段拷贝。</p>
     *
     * @param data 事件循环刚读到的数据（已 flip 到读模式）
     * @return true 表示可原地解析
     */
    public boolean canParseInPlace(ByteBuffer data) {
        if (data == null || !data.hasRemaining() || !data.hasArray()) {
            return false;
        }
        if (parseState != ParseState.REQUEST_LINE) {
            return false;
        }
        ByteBuffer lineBuf = buf;
        return lineBuf == null || lineBuf.position() >= lineBuf.limit();
    }

    /**
     * 原地解析：把解析缓冲临时指向 socket 读缓冲，直接在其上推进状态机。
     *
     * <p>收益：常规请求（一次 read 读到完整请求）不再把读缓冲整段复制进行缓冲；
     * 请求体在无流水线残留时直接切片为只读视图（零拷贝）。请求未读完时，未消费的
     * 残片会搬回行缓冲，后续 {@code feed} 走原有路径，语义与原先完全一致。</p>
     *
     * @param data 事件循环刚读到的数据（已 flip 到读模式）
     * @return 1=完整请求；0=需要更多数据；-1=解析错误；-2=不可原地解析，调用方应回退 {@link #feed(ByteBuffer)}
     */
    public int feedInPlace(ByteBuffer data) {
        if (!canParseInPlace(data)) {
            return -2;
        }
        ByteBuffer saved = buf;
        try {
            buf = data;
            int r = feed(null);
            if (r != 0) {
                return r;
            }
            // 请求未完整：未消费残片必须在读缓冲被复用前搬回行缓冲，下一次 feed 才能续上
            int remainder = data.remaining();
            if (saved == null) {
                saved = ByteBuffer.allocate(Math.max(8192, remainder));
            }
            saved.clear();
            if (remainder > saved.capacity()) {
                return -1;
            }
            saved.put(data);
            saved.flip();
            return 0;
        } finally {
            buf = saved;
        }
    }

    /**
     * 非阻塞增量解析:将新读到的数据并入解析缓冲并推进状态机。
     *
     * @param data 事件循环读到的数据(可空,表示无新数据仅推进)
     * @return 1=完整请求已解析完成;0=需要更多数据;-1=解析错误
     */
    public int feed(ByteBuffer data) {
        ensureBuf();
        // BODY 阶段:直接消费 data,不并入行解析缓冲,避免大 body 撑爆 8K 缓冲
        if (parseState == ParseState.BODY && !chunked) {
            if (streamed) {
                // 流式：直接把 data 里的体字节投进通道（背压时**不取字节**，留待下轮）
                return feedStreamBody(data);
            }
            if (data != null && data.hasRemaining()) {
                int toCopy = Math.min(data.remaining(), bodyRemaining);
                if (body == null) {
                    body = new byte[bodyRemaining];
                }
                data.get(body, body.length - bodyRemaining, toCopy);
                bodyRemaining -= toCopy;
            }
            if (bodyRemaining > 0) {
                return 0;
            }
            parseState = ParseState.COMPLETE;
            return 1;
        }

        // 行解析阶段(REQUEST_LINE / HEADERS / chunked BODY):并入缓冲
        if (data != null && data.hasRemaining()) {
            buf.compact();
            // 按需拷贝:只放入 buf 能容纳的部分,剩余留在 data(调用方 compact 保留,下一轮继续 feed)。
            // 原实现要求 data 全部装入,SSL 路径一次 read 解出 16KB 明文(含 keep-alive 后续数据)
            // 超过 8KB 行缓冲即误报"超长行"(-1),导致请求解析失败、连接被关闭
            int toCopy = Math.min(data.remaining(), buf.remaining());
            if (toCopy == 0) {
                // buf 已满但仍未解析出完整行 → 真·超长行
                return -1;
            }
            // 零分配:直接从 data 转移到 buf,避免临时 byte[] 分配
            int oldLimit = data.limit();
            data.limit(data.position() + toCopy);
            buf.put(data);
            data.limit(oldLimit);
            buf.flip();
        }

        while (true) {
            switch (parseState) {
                case REQUEST_LINE -> {
                    // 字节级解析:不再为整行请求行分配临时 String
                    int lf = indexOfLineFeed();
                    if (lf < 0) {
                        return 0;
                    }
                    parseRequestLineFromBuf(lf);
                    parseState = ParseState.HEADERS;
                }
                case HEADERS -> {
                    // 字节级解析:请求头逐行就地取值,只对最终的名字/值建 String
                    int lf = indexOfLineFeed();
                    if (lf < 0) {
                        return 0;
                    }
                    if (parseHeaderLineFromBuf(lf) == HEADER_END) {
                        // 头结束,确定请求体读取策略
                        String te = headers.get("transfer-encoding");
                        if (te != null && containsIgnoreCase(te, "chunked")) {
                            chunked = true;
                            chunkHeaderPending = true;
                            parseState = ParseState.BODY;
                        } else {
                            String cl = headers.get("content-length");
                            bodyRemaining = cl != null ? Integer.parseInt(cl.trim()) : 0;
                            if (bodyRemaining > maxRequestSize) {
                                return -1;
                            }
                            // 流式请求体：体大于阈值时不物化，先派发 handler 再边收边喂
                            if (streamBodyEnabled && bodyRemaining > streamBodyThreshold) {
                                streamed = true;
                                bodyChannel = new BodyChannel(8);
                                parseState = ParseState.BODY;
                                feedStreamBody();
                                // 2 = 头已就绪、体仍在流（服务器据此立即派发 worker）
                                return 2;
                            }
                            if (bodyRemaining == 0) {
                                body = new byte[0];
                                parseState = ParseState.COMPLETE;
                                return 1;
                            }
                            parseState = ParseState.BODY;
                            // BODY 阶段直接消费 buf 中已有数据
                            return feedBufBody();
                        }
                    }
                }
                case BODY -> {
                    if (chunked) {
                        int r = feedChunked();
                        if (r == 0) {
                            return 0;
                        }
                        if (r < 0) {
                            return -1;
                        }
                    } else {
                        int r = streamed ? feedStreamBody() : feedBufBody();
                        if (r == 0) {
                            return 0;
                        }
                        if (r < 0) {
                            return -1;
                        }
                    }
                }
                case COMPLETE -> {
                    return 1;
                }
                // 补充 default 兜底分支：未预期的取值直接抛出异常
                default -> throw new IllegalStateException("未预期的取值: " + parseState);
            }
        }
    }

    /**
     * 重放解析缓冲中已缓存的下一条请求（HTTP pipelining）。
     *
     * <p>一次 socket read 可能把多条请求一起读进解析缓冲；{@link #feed(ByteBuffer)}
     * 只推进到第一条就返回 1，剩余字节仍留在缓冲里。调用本方法可在不读 socket 的情况下
     * 继续解出后续请求。</p>
     *
     * <p><b>前置条件</b>：调用前必须先 {@link #resetForNextRequest()}。状态机处于
     * {@code COMPLETE} 时 {@code feed(null)} 会直接返回 1，否则会重复处理上一条请求。</p>
     *
     * @return 1=又解析出一条完整请求；0=缓冲不足，需要真正读 socket；-1=解析错误
     */
    public int feedBuffered() {
        return feed(null);
    }

    /**
     * 把解析缓冲里**残留的请求体字节**继续投进通道（不读 socket）。
     *
     * <p>背压场景的关键入口：队列空出位置后，事件循环用它把 `st.readBuf` 里已读到、
     * 但当时通道满没喂进去的字节补喂进去；否则那些字节会静静躺在缓冲里，而对端已把
     * 数据全部送进内核、不再产生可读事件（实测 1 MiB 流式就是这样挂住的）。</p>
     *
     * @return 1=体已收完；0=还需更多（含通道仍满）
     */
    public int pumpStreamBody() {
        if (!streamed) {
            return 1;
        }
        return feedStreamBody();
    }

    /**
     * 当前解析缓冲里是否还有未消费的字节（可能是下一条 pipeline 请求的前缀）。
     *
     * @return 有残留字节返回 true
     */
    public boolean hasBufferedInput() {
        return buf != null && buf.hasRemaining();
    }

    /**
     * 当前正在接收的定长(非 chunked)请求体剩余字节数;其余状态恒为 0。
     *
     * <p>供服务端读循环做读缓冲自适应扩容:Content-Length 已知且显著大于
     * 默认读缓冲时按剩余量一次性扩容,把大请求体的 socket read 轮次从
     * 「体量/默认缓冲」次降为个位数。</p>
     *
     * @return 定长请求体剩余字节数;chunked 或非 BODY 态返回 0
     */
    public int remainingFixedBody() {
        return (parseState == ParseState.BODY && !chunked) ? bodyRemaining : 0;
    }

    /**
     * 读缓冲扩容建议(字节);-1 表示当前不处于「定长 body 待接收」态,无扩容建议。
     *
     * <p>定长 BODY 态返回剩余体量——此时请求头已解析完,据此扩容可让后续 body
     * 字节以大缓冲少轮次消费。注意该值随消费递减,尾部会小于默认缓冲,但只应
     * 用于「扩容」判断,不应据此缩容(大请求尾部缩容会导致连续大请求场景
     * 每请求「缩了又扩」的重配开销)。</p>
     *
     * @return 建议扩容到的容量;-1 表示无扩容建议
     */
    public int growReadBufferHint() {
        return (parseState == ParseState.BODY && !chunked) ? bodyRemaining : -1;
    }

    /**
     * 刚完成请求的 body 长度;仅 {@code COMPLETE} 态有效,其余返回 -1。
     *
     * <p>供读缓冲缩容决策:只有当刚完成的请求本身用不到大缓冲
     * (body 长度 ≤ 默认缓冲)时,才把连接读缓冲缩回默认尺寸;连续大请求之间
     * 保持大缓冲,避免每请求重配。</p>
     *
     * @return 刚完成请求的 body 字节数;非 COMPLETE 态返回 -1
     */
    public int completedRequestBodySize() {
        if (parseState != ParseState.COMPLETE) {
            return -1;
        }
        if (body != null) {
            return body.length;
        }
        return bodyView != null ? bodyView.remaining() : 0;
    }

    /**
     * 从解析缓冲消费请求体(非 chunked)。返回 0=还需更多;1=完成;-1=错误。
     * @return 结果数值
     */
    /**
     * 流式请求体开关（由 NIO 服务器在每次 feed 前置位；AIO 不开启，保持全量物化）。
     */
    private boolean streamBodyEnabled;
    /**
     * 流式请求体的触发阈值（字节）。
     */
    private long streamBodyThreshold = 1024L * 1024L;
    /**
     * 请求体通道（流式时非 null；事件循环 offer，worker 通过输入流消费）。
     */
    private BodyChannel bodyChannel;
    /**
     * 当前请求是否已进入流式。
     */
    private boolean streamed;

    private int feedBufBody() {
        if (bodyRemaining == 0) {
            parseState = ParseState.COMPLETE;
            return 1;
        }
        int avail = buf.remaining();
        if (avail == 0) {
            return 0;
        }
        if (avail == bodyRemaining && body == null) {
            // 请求体恰好是解析缓冲的全部剩余内容（无 pipeline 后续字节）时，
            // 切片成只读视图，省掉一次 byte[] 分配与拷贝。若有后续字节，
            // compact() 会把它们搬到缓冲头部覆盖 body 区域，必须走复制路径。
            ByteBuffer view = buf.slice();
            view.limit(bodyRemaining);
            buf.position(buf.position() + bodyRemaining);
            bodyView = view.asReadOnlyBuffer();
            bodyRemaining = 0;
            parseState = ParseState.COMPLETE;
            return 1;
        }
        int toCopy = Math.min(avail, bodyRemaining);
        if (body == null) {
            body = new byte[bodyRemaining];
        }
        buf.get(body, body.length - bodyRemaining, toCopy);
        bodyRemaining -= toCopy;
        if (bodyRemaining > 0) {
            return 0;
        }
        parseState = ParseState.COMPLETE;
        return 1;
    }

    /**
     * 消费 chunked 编码:推进 chunk 头/体,直至终止 chunk(0)。返回 0=还需更多;1=完成;-1=错误。
     * @return 结果数值
     */
    /**
     * 由服务器在请求开始前配置流式能力（NIO 开启，AIO 不开启）。
     *
     * @param enabled   是否允许流式
     * @param threshold 触发阈值（字节）
     */
    public void enableBodyStream(boolean enabled, long threshold) {
        this.streamBodyEnabled = enabled;
        this.streamBodyThreshold = Math.max(0L, threshold);
    }

    

    /**
     * 消费流式请求体：只从解析缓冲取字节放进通道，不再物化 `byte[]`。
     *
     * <p>队列满时**不取字节**直接返回 0，由调用方摘除读兴趣实现背压——这样不会丢字节。</p>
     *
     * @return 0=还需更多（或背压），1=体已收完
     */
    private int feedStreamBody() {
        return feedStreamBody(buf);
    }

    private int feedStreamBody(ByteBuffer data) {
        if (bodyRemaining == 0) {
            bodyChannel.finish();
            return 1;
        }
        if (!bodyChannel.hasRoom()) {
            return 0;
        }
        int avail = data == null ? 0 : data.remaining();
        if (avail == 0) {
            return 0;
        }
        int take = Math.min(avail, bodyRemaining);
        byte[] segment = new byte[take];
        data.get(segment);
        bodyRemaining -= take;
        bodyChannel.offer(segment);
        if (bodyRemaining == 0) {
            bodyChannel.finish();
            return 1;
        }
        return 0;
    }

    /**
     * 请求体通道（流式时非 null，供服务器挂钩重挂读兴趣的回调）。
     *
     * @return 通道；非流式返回 null
     */
    public BodyChannel getBodyChannel() {
        return bodyChannel;
    }

    /**
     * 体是否因队列满而需要暂停读（背压）。
     *
     * @return true 表示应摘除读兴趣
     */
    public boolean isBodyBackpressured() {
        return streamed && bodyChannel != null && bodyRemaining > 0 && !bodyChannel.hasRoom();
    }

    /**
     * 流式体是否已被消费方读完并全部取走（用于 keep-alive 判定）。
     *
     * @return true 表示已读完
     */
    public boolean isBodyConsumed() {
        return streamed && bodyChannel != null && bodyChannel.isFinished() && bodyChannel.pendingSegments() == 0;
    }

    /**
     * 让流式体以异常结束（断链 / 停机 / 读超时），唤醒阻塞中的消费者。
     *
     * @param cause 原因
     */
    public void failBodyStream(IOException cause) {
        if (streamed && bodyChannel != null) {
            bodyChannel.fail(cause);
        }
    }

    private int feedChunked() {
        while (true) {
            if (chunkHeaderPending) {
                String line = nextLineFromBuf();
                if (line == null) {
                    return 0;
                }
                int semi = line.indexOf(';');
                String sizePart = (semi > 0 ? line.substring(0, semi) : line).trim();
                try {
                    chunkRemaining = Integer.parseInt(sizePart, 16);
                } catch (NumberFormatException e) {
                    return -1;
                }
                if (chunkRemaining == 0) {
                    // 终止 chunk:消费尾部 CRLF
                    if (nextLineFromBuf() == null) {
                        return 0;
                    }
                    // 容量数组裁剪回实际内容长度,保持 body.length == 实际字节数语义
                    if (body != null && bodyLength != body.length) {
                        body = Arrays.copyOf(body, bodyLength);
                    }
                    parseState = ParseState.COMPLETE;
                    return 1;
                }
                if (chunkRemaining > maxRequestSize) {
                    return -1;
                }
                chunkHeaderPending = false;
                // 不预分配 body:原实现按 min(maxRequestSize,1MB) 预分配整块，
                // 而 appendBody 把 body.length 当作「已填充字节数」，导致每个 chunked
                // 请求体都变成「1MB 零字节 + 真实数据」。这里保持 null，由 appendBody
                // 按实际 chunk 长度增量扩容。
            } else {
                int avail = buf.remaining();
                if (avail == 0) {
                    return 0;
                }
                int toCopy = Math.min(avail, chunkRemaining);
                body = appendBody(buf.array(), buf.arrayOffset() + buf.position(), toCopy);
                buf.position(buf.position() + toCopy);
                chunkRemaining -= toCopy;
                if (chunkRemaining > 0) {
                    return 0;
                }
                // chunk 结束,消费尾部 CRLF,进入下一个 chunk 头
                chunkHeaderPending = true;
                if (nextLineFromBuf() == null) {
                    return 0;
                }
            }
        }
    }

    /**
     * 追加分块请求体:容量按几何级数(2x)增长,避免原「每 chunk 精确扩容」的
     * O(n²) 全量拷贝(如 256KB 体按 8KB 行缓冲分块需 ~33 次全量复制)。
     *
     * <p>{@link #body} 此处是容量数组,实际内容长度记在 {@link #bodyLength};
     * chunked 完成时裁剪,对外仍保持 {@code body.length == 实际字节数}。
     * 代价:峰值内存至多 2 倍容量超配 + 完成时一次拷贝归位。</p>
     *
     * @param src 方法入参 src
     * @param off 方法入参 off
     * @param len 方法入参 len
     * @return 结果值
     */
    private byte[] appendBody(byte[] src, int off, int len) {
        int required = bodyLength + len;
        if (body == null) {
            body = new byte[Math.max(len, 1024)];
        } else if (required > body.length) {
            // 2x 容量不够时按需取 required;总量受 maxRequestSize 约束在 int 范围内
            body = Arrays.copyOf(body, Math.max(body.length << 1, required));
        }
        System.arraycopy(src, off, body, bodyLength, len);
        bodyLength = required;
        return body;
    }

    /**
     * 懒分配行解析缓冲:空闲连接(从未收到数据)不占用 8KB。
     * 初始为"空读取模式":limit=0,首次 feed 时 compact 不会误移动垃圾数据。
     */
    private void ensureBuf() {
        if (buf == null) {
            buf = ByteBuffer.allocate(8192);
            buf.limit(0);
        }
    }

    /**
     * 从解析缓冲读取一行(以 \n 结尾,剔除 \r)。找不到完整行返回 null(不移除数据)。
     * <p>仅供 chunked 行协议使用;请求行与请求头走字节级解析,不经过此处。</p>
     * @return 结果字符串
     */
    private String nextLineFromBuf() {
        int start = buf.position();
        int limit = buf.limit();
        for (int i = start; i < limit; i++) {
            if (buf.get(i) == (byte) '\n') {
                int lineEnd = i;
                int contentLen = lineEnd - start;
                if (contentLen > 0 && buf.get(lineEnd - 1) == (byte) '\r') {
                    contentLen--;
                }
                String line = new String(buf.array(), buf.arrayOffset() + start, contentLen,
                        StandardCharsets.ISO_8859_1);
                buf.position(lineEnd + 1);
                return line;
            }
        }
        return null;
    }

    /**
     * 从当前位置查找行尾 {@code \n} 的绝对下标,不移动 position。
     *
     * @return 行尾下标;缓冲中还没有完整行时返回 -1
     */
    private int indexOfLineFeed() {
        int limit = buf.limit();
        for (int i = buf.position(); i < limit; i++) {
            if (buf.get(i) == (byte) '\n') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 计算当前行内容的终点(去掉行尾 {@code \n} 与紧邻的 {@code \r})。
     *
     * @param lf 行尾 {@code \n} 的绝对下标
     * @return 内容终点(不含该下标)
     */
    private int lineContentEnd(int lf) {
        int start = buf.position();
        return lf > start && buf.get(lf - 1) == (byte) '\r' ? lf - 1 : lf;
    }

    /**
     * 判断字节是否会被 {@link String#trim()} 剔除(可视作 HTTP 的 OWS/控制字符)。
     *
     * @param b 字节
     * @return true 表示该字节会被 trim 掉
     */
    private static boolean isTrimByte(byte b) {
        return (b & 0xFF) <= 0x20;
    }

    /**
     * 由解析缓冲的一段区间构造 ISO-8859-1 字符串(构造时复制,不持有缓冲引用)。
     *
     * @param off 起始下标
     * @param len 长度
     * @return 字符串,长度为 0 时返回空串
     */
    private String asciiString(int off, int len) {
        if (len <= 0) {
            return "";
        }
        String resident = residentHeaderValue(off, len);
        if (resident != null) {
            return resident;
        }
        return new String(buf.array(), buf.arrayOffset() + off, len, StandardCharsets.ISO_8859_1);
    }

    /**
     * 头值精确驻留表。只复用字节完全相同的协议常量，不做大小写或空白归一化，
     * 因而不会改变既有 getHeader 语义；自定义值继续创建独立 String。
     */
    private String residentHeaderValue(int off, int len) {
        byte[] a = buf.array();
        int base = buf.arrayOffset() + off;
        if (len == 8 && matchesBytes(a, base, "keep-alive")) {
            return "keep-alive";
        }
        if (len == 5 && matchesBytes(a, base, "close")) {
            return "close";
        }
        if (len == 7 && matchesBytes(a, base, "upgrade")) {
            return "upgrade";
        }
        if (len == 9 && matchesBytes(a, base, "websocket")) {
            return "websocket";
        }
        if (len == 10 && matchesBytes(a, base, "application")) {
            return "application";
        }
        return null;
    }

    private static boolean matchesBytes(byte[] bytes, int base, String expected) {
        for (int i = 0; i < expected.length(); i++) {
            if (bytes[base + i] != (byte) expected.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断缓冲中从 {@code off} 开始的字节是否与给定 ASCII 字面量完全相同。
     *
     * @param off      起始下标
     * @param expected 期望字面量
     * @return true 表示完全相同
     */
    private boolean matchesAscii(int off, String expected) {
        byte[] a = buf.array();
        int base = buf.arrayOffset() + off;
        for (int i = 0; i < expected.length(); i++) {
            if (a[base + i] != (byte) expected.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断缓冲中从 {@code off} 开始的字节是否与给定 ASCII 字面量忽略大小写相同。
     *
     * <p>HTTP 方法名大小写不敏感（RFC 9110 §9.1：方法名区分大小写，但实现必须按
     * 大小写不敏感解析 — 实际请求中 {@code get}/{@code Get} 均需识别为 {@code GET}），
     * 而 {@link #matchesAscii} 是精确比较。此处按 ASCII 折叠比较，非字母字节只做相等
     * 判定，不会把数字或符号误判成字母。</p>
     *
     * @param off      起始下标
     * @param expected 期望字面量（大写）
     * @return true 表示忽略大小写相同
     */
    private boolean matchesAsciiIgnoreCase(int off, String expected) {
        byte[] a = buf.array();
        int base = buf.arrayOffset() + off;
        for (int i = 0; i < expected.length(); i++) {
            int b = a[base + i] & 0xFF;
            int e = expected.charAt(i);
            if (b != e && asciiLower(b) != asciiLower(e)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 把 ASCII 大写字母折叠为小写，其它字节原样返回。
     *
     * @param c 字节值（0~255）
     * @return 折叠后的值
     */
    private static int asciiLower(int c) {
        return (c >= 'A' && c <= 'Z') ? c + ('a' - 'A') : c;
    }

    /**
     * 取得可复用的临时字节数组(头部名转小写用),避免每请求再分配一次。
     *
     * <p>同一连接的 {@link NioServerRequest} 在任一时刻只有一个线程 feed
     * (事件循环内联分发,或 worker 处理期间摘除读兴趣),因此复用安全。</p>
     *
     * @param len 需要的长度
     * @return 长度不小于 {@code len} 的字节数组
     */
    private byte[] scratch(int len) {
        byte[] s = scratchBuf;
        if (s == null || s.length < len) {
            s = new byte[Math.max(len, 64)];
            scratchBuf = s;
        }
        return s;
    }

    /**
     * 读取请求方法:常见方法直接返回常量,省掉每个请求一次字符串分配。
     *
     * <p>大小写不敏感：{@code get}/{@code Get}/{@code GET} 都识别为 {@code GET}
     * （与 {@link #getMethod()} 原有的 {@code toUpperCase()} 语义一致）。</p>
     *
     * @param off 起始下标
     * @param len 长度
     * @return 方法名
     */
    private String methodOrString(int off, int len) {
        return switch (len) {
            case 3 -> matchesAsciiIgnoreCase(off, "GET") ? "GET" : asciiString(off, len);
            case 4 -> matchesAsciiIgnoreCase(off, "POST") ? "POST"
                    : matchesAsciiIgnoreCase(off, "PUT") ? "PUT"
                    : matchesAsciiIgnoreCase(off, "HEAD") ? "HEAD"
                    : asciiString(off, len);
            case 5 -> matchesAsciiIgnoreCase(off, "PATCH") ? "PATCH" : asciiString(off, len);
            case 6 -> matchesAsciiIgnoreCase(off, "DELETE") ? "DELETE" : asciiString(off, len);
            case 7 -> matchesAsciiIgnoreCase(off, "OPTIONS") ? "OPTIONS" : asciiString(off, len);
            default -> asciiString(off, len);
        };
    }

    /**
     * 直接在解析缓冲上解析请求行,不产生整行临时字符串。
     *
     * <p>与原实现逐字对齐:第一个空格前为方法,第二个空格前为 URI(无第二个空格时
     * 直到行尾),其后的 HTTP 版本按 {@code trim()} 语义去掉两端空白。URI 中的
     * {@code ?} 之后为查询串,无查询串时 {@code path} 直接复用 {@code uri}。</p>
     *
     * @param lf 行尾 {@code \n} 的绝对下标
     */
    private void parseRequestLineFromBuf(int lf) {
        int start = buf.position();
        int end = lineContentEnd(lf);
        int s1 = -1;
        for (int i = start; i < end; i++) {
            if (buf.get(i) == (byte) ' ') {
                s1 = i;
                break;
            }
        }
        if (s1 < 0) {
            buf.position(lf + 1);
            throw new IllegalArgumentException("Invalid request line: " + asciiString(start, end - start));
        }
        int s2 = -1;
        for (int i = s1 + 1; i < end; i++) {
            if (buf.get(i) == (byte) ' ') {
                s2 = i;
                break;
            }
        }
        this.method = methodOrString(start, s1 - start);
        // 解析期就把枚举定型：getMethod() 每请求被过滤器链、路由分发、访问日志调用
        // 2~4 次，原来每次都做 toUpperCase() 分配 + Enum.valueOf 的哈希查找。
        // methodOrString 已把常见方法规范化为大写字面量，这里按长度直接映射，
        // 非标准方法名才回落到 valueOf。语义与原 getMethod() 完全一致：
        // 空方法名 → GET，未识别的 → OPTIONS。
        this.methodCache = resolveMethod(this.method);
        int uriStart = s1 + 1;
        int uriEnd = s2 > 0 ? s2 : end;
        this.uri = asciiString(uriStart, uriEnd - uriStart);
        if (s2 > 0) {
            int vs = s2 + 1;
            int ve = end;
            while (vs < ve && isTrimByte(buf.get(vs))) {
                vs++;
            }
            while (ve > vs && isTrimByte(buf.get(ve - 1))) {
                ve--;
            }
            this.httpVersion = ve - vs == 8 && matchesAscii(vs, "HTTP/1.1")
                    ? "HTTP/1.1" : asciiString(vs, ve - vs);
        }
        buf.position(lf + 1);
        int q = this.uri.indexOf('?');
        if (q >= 0) {
            this.path = this.uri.substring(0, q);
            this.queryString = this.uri.substring(q + 1);
        } else {
            this.path = this.uri;
            this.queryString = null;
        }
    }

    /**
     * 直接在解析缓冲上解析一个请求头行,不产生整行临时字符串。
     *
     * <p>语义与原实现一致:冒号前的名字按 {@code trim()} 去空白并转小写,冒号后的值
     * 按 {@code trim()} 去空白;没有冒号(或名字为空)的行直接忽略。</p>
     *
     * @param lf 行尾 {@code \n} 的绝对下标
     * @return {@link #HEADER_END} 表示空行(头部结束),{@link #HEADER_PARSED} 表示已消费一行
     */
    private int parseHeaderLineFromBuf(int lf) {
        int start = buf.position();
        int end = lineContentEnd(lf);
        if (end == start) {
            buf.position(lf + 1);
            return HEADER_END;
        }
        int colon = -1;
        for (int i = start; i < end; i++) {
            if (buf.get(i) == (byte) ':') {
                colon = i;
                break;
            }
        }
        buf.position(lf + 1);
        if (colon <= start) {
            return HEADER_PARSED;
        }
        int nameEnd = colon;
        while (nameEnd > start && isTrimByte(buf.get(nameEnd - 1))) {
            nameEnd--;
        }
        int valueStart = colon + 1;
        while (valueStart < end && isTrimByte(buf.get(valueStart))) {
            valueStart++;
        }
        int valueEnd = end;
        while (valueEnd > valueStart && isTrimByte(buf.get(valueEnd - 1))) {
            valueEnd--;
        }
        headers.put(lowerAsciiString(start, nameEnd - start), asciiString(valueStart, valueEnd - valueStart));
        return HEADER_PARSED;
    }

    /**
     * 常见请求头名预驻留字典（全小写）。
     *
     * <p>HTTP 请求头名高度重复：解析时若能按字节比对直接命中常量，
     * 即可省掉每个请求每个头一次 {@code new String} 分配与入 map 前的重复哈希。
     * 覆盖 RFC 9110/9111 常用头与常见代理头；未命中走原路径按需建串。</p>
     */
    private static final String[] COMMON_HEADER_NAMES = {
            "accept", "accept-charset", "accept-encoding", "accept-language", "accept-ranges",
            "authorization", "cache-control", "connection", "content-disposition",
            "content-encoding", "content-length", "content-location", "content-range",
            "content-type", "cookie", "date", "etag", "expect", "expires", "from", "host",
            "if-match", "if-modified-since", "if-none-match", "if-range",
            "if-unmodified-since", "last-modified", "location", "max-forwards", "origin",
            "pragma", "proxy-authorization", "proxy-connection", "range", "referer",
            "retry-after", "server", "te", "trailer", "transfer-encoding", "upgrade",
            "user-agent", "vary", "via", "warning", "www-authenticate",
            "x-forwarded-for", "x-forwarded-host", "x-forwarded-proto", "x-real-ip",
            "x-requested-with"
    };

    /**
     * 头名字典的开放寻址哈希表（容量 128，折叠大小写后 FNV-1a 散列）。
     *
     * <p>对 51 个字典项做线性扫描时，短头名（如 host）平均要比较 40+ 次长度
     * 才能命中，是请求解析热点。哈希化后每头名 1~2 次探测即可定位；冲突仍以
     * 逐字节忽略大小写校验兜底，正确性与散列质量无关。</p>
     */
    private static final int HEADER_NAME_TABLE_SIZE = 128;
    private static final String[] HEADER_NAME_TABLE = new String[HEADER_NAME_TABLE_SIZE];

    static {
        for (String name : COMMON_HEADER_NAMES) {
            int h = 0x811c9dc5;
            for (int i = 0; i < name.length(); i++) {
                h = (h ^ (name.charAt(i) & 0xff)) * 0x01000193;
            }
            int idx = h & (HEADER_NAME_TABLE_SIZE - 1);
            while (HEADER_NAME_TABLE[idx] != null) {
                idx = (idx + 1) & (HEADER_NAME_TABLE_SIZE - 1);
            }
            HEADER_NAME_TABLE[idx] = name;
        }
    }

    /**
     * 在解析缓冲上按字节比对头名（忽略 ASCII 大小写），命中预驻留字典则零分配返回常量。
     *
     * @param a    解析缓冲底层数组
     * @param base 头名起始绝对下标
     * @param len  头名长度
     * @return 字典中的小写常量；未命中返回 null
     */
    private static String canonicalHeaderName(byte[] a, int base, int len) {
        int h = 0x811c9dc5;
        for (int i = 0; i < len; i++) {
            byte b = a[base + i];
            if (b >= 'A' && b <= 'Z') {
                b = (byte) (b + 32);
            }
            h = (h ^ (b & 0xff)) * 0x01000193;
        }
        int idx = h & (HEADER_NAME_TABLE_SIZE - 1);
        String slot;
        while ((slot = HEADER_NAME_TABLE[idx]) != null) {
            if (slot.length() == len && matchesIgnoreCase(a, base, slot)) {
                return slot;
            }
            idx = (idx + 1) & (HEADER_NAME_TABLE_SIZE - 1);
        }
        return null;
    }

    /**
     * 判断缓冲中 [base, base+len) 的 ASCII 字节忽略大小写后是否与给定小写常量一致。
     *
     * @param a      缓冲底层数组
     * @param base   起始绝对下标
     * @param target 全小写目标常量（长度须与比对范围一致）
     * @return true 一致
     */
    private static boolean matchesIgnoreCase(byte[] a, int base, String target) {
        for (int i = 0; i < target.length(); i++) {
            byte b = a[base + i];
            if (b >= 'A' && b <= 'Z') {
                b = (byte) (b + 32);
            }
            if (b != target.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 读取头部名并就地转小写(HTTP 头部名只允许 ASCII,超出范围按原字节保留)。
     *
     * <p>常见头名先查预驻留字典，命中直接返回共享常量，消除每请求每头的
     * String 分配；未命中才按需建串。</p>
     *
     * @param off 起始下标
     * @param len 长度
     * @return 小写头部名
     */
    private String lowerAsciiString(int off, int len) {
        if (len <= 0) {
            return "";
        }
        byte[] a = buf.array();
        int base = buf.arrayOffset() + off;
        // 快路径：常见头名命中预驻留字典，零分配
        String canonical = canonicalHeaderName(a, base, len);
        if (canonical != null) {
            return canonical;
        }
        boolean hasUpper = false;
        for (int i = 0; i < len; i++) {
            byte b = a[base + i];
            if (b >= 'A' && b <= 'Z') {
                hasUpper = true;
                break;
            }
        }
        if (!hasUpper) {
            return new String(a, base, len, StandardCharsets.ISO_8859_1);
        }
        byte[] lower = scratch(len);
        for (int i = 0; i < len; i++) {
            byte b = a[base + i];
            lower[i] = b >= 'A' && b <= 'Z' ? (byte) (b + 32) : b;
        }
        return new String(lower, 0, len, StandardCharsets.ISO_8859_1);
    }

    /**
     * 当前解析状态(供事件循环判断)
     * @return 解析状态 对象
     */
    ParseState parseState() {
        return parseState;
    }

    @Override public String getUri() { return uri; }
    @Override public String getPath() { return path; }

    /**
     * 就地改写路径：NIO/AIO 共用本请求对象，改写后路由、后续过滤器与访问日志都读新值。
     *
     * @param path 新路径
     */
    @Override
    public void setPath(String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        this.path = path;
        setAttribute(ATTR_REWRITTEN_PATH, path);
    }
    @Override public HttpMethod getMethod() {
        HttpMethod cached = methodCache;
        if (cached != null) {
            return cached;
        }
        // 兜底：正常情况下解析期已填好 methodCache；此处覆盖「未经解析直接构造/注入
        // method」的场景，判定逻辑与解析期共用 resolveMethod，不出现第二份实现。
        HttpMethod resolved = resolveMethod(method);
        methodCache = resolved;
        return resolved;
    }

    /**
     * 把方法名字符串解析为 {@link HttpMethod}。
     *
     * <p>判定口径：空方法名 → {@code GET}；标准方法名（忽略大小写）→ 对应枚举；
     * 其它 → {@code OPTIONS}（与原实现一致）。标准方法按长度分支直接返回枚举常量，
     * 避免 {@code toUpperCase()} 分配与 {@code Enum.valueOf} 的哈希查找——解析期
     * 已把常见方法规范化为大写字面量，绝大多数请求走常量分支。</p>
     *
     * @param methodName 方法名，可为 null/空
     * @return 方法枚举，永不为 null
     */
    private static HttpMethod resolveMethod(String methodName) {
        if (StringUtils.isEmpty(methodName)) {
            return HttpMethod.GET;
        }
        switch (methodName.length()) {
            case 3:
                if (methodName.equals("GET")) {
                    return HttpMethod.GET;
                }
                if (methodName.equals("PUT")) {
                    return HttpMethod.PUT;
                }
                break;
            case 4:
                if (methodName.equals("POST")) {
                    return HttpMethod.POST;
                }
                if (methodName.equals("HEAD")) {
                    return HttpMethod.HEAD;
                }
                if (methodName.equals("COPY")) {
                    return HttpMethod.COPY;
                }
                if (methodName.equals("MOVE")) {
                    return HttpMethod.MOVE;
                }
                if (methodName.equals("LOCK")) {
                    return HttpMethod.LOCK;
                }
                break;
            case 5:
                if (methodName.equals("PATCH")) {
                    return HttpMethod.PATCH;
                }
                if (methodName.equals("MKCOL")) {
                    return HttpMethod.MKCOL;
                }
                break;
            case 6:
                if (methodName.equals("DELETE")) {
                    return HttpMethod.DELETE;
                }
                if (methodName.equals("UNLOCK")) {
                    return HttpMethod.UNLOCK;
                }
                break;
            case 7:
                if (methodName.equals("OPTIONS")) {
                    return HttpMethod.OPTIONS;
                }
                break;
            case 8:
                if (methodName.equals("PROPFIND")) {
                    return HttpMethod.PROPFIND;
                }
                break;
            case 9:
                if (methodName.equals("PROPPATCH")) {
                    return HttpMethod.PROPPATCH;
                }
                break;
            default:
                break;
        }
        // 非标准方法名（或大小写变体）：保持原实现的「忽略大小写后匹配枚举」语义。
        try {
            return HttpMethod.valueOf(methodName.toUpperCase());
        } catch (IllegalArgumentException e) {
            return HttpMethod.OPTIONS;
        }
    }
    @Override public String getHeader(String name) {
        // headers 的 key 在解析时已统一小写。调用方传小写字面量（如 "connection"、
        // "upgrade"）时可直接命中，省掉每次 toLowerCase() 的字符扫描与可能的分配；
        // 传含大写时先按字典做零分配规范化（命中即用常量查表），字典未命中才回落到
        // 原来的 toLowerCase() 兜底（语义不变，且不再受默认 Locale 影响）。
        java.util.Map<String, String> h = headers;
        String v = h.get(name);
        if (v != null) {
            return v;
        }
        String canonical = canonicalHeaderName(name);
        if (canonical != null) {
            v = h.get(canonical);
            if (v != null) {
                return v;
            }
        }
        return h.get(name.toLowerCase());
    }

    /**
     * 把字符串形式的头名按 ASCII 大小写折叠后查预驻留字典（零分配）。
     *
     * <p>与解析期的 {@link #canonicalHeaderName(byte[], int, int)} 共用同一张
     * {@link #HEADER_NAME_TABLE}：命中即返回全小写常量，调用方可直接用它查 headers。
     * 未命中返回 null，由调用方按原路径 {@code toLowerCase()} 兜底。</p>
     *
     * @param name 头名（可含大写）
     * @return 字典中的全小写常量；未命中返回 null
     */
    private static String canonicalHeaderName(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        int h = 0x811c9dc5;
        for (int i = 0; i < name.length(); i++) {
            int c = name.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c += 32;
            } else if (c > 0x7F) {
                // 非 ASCII 头名不在字典内（RFC 头名只允许 token 字符）
                return null;
            }
            h = (h ^ (c & 0xff)) * 0x01000193;
        }
        int idx = h & (HEADER_NAME_TABLE_SIZE - 1);
        String slot;
        while ((slot = HEADER_NAME_TABLE[idx]) != null) {
            if (slot.length() == name.length() && slot.equalsIgnoreCase(name)) {
                return slot;
            }
            idx = (idx + 1) & (HEADER_NAME_TABLE_SIZE - 1);
        }
        return null;
    }
    /**
     * 覆写默认判定：解析后首次调用时计算并缓存，之后退化为一次字段读。
     *
     * @return true 表示是 WebSocket 升级请求
     */
    @Override
    public boolean isWebSocketUpgrade() {
        byte cached = wsUpgradeCache;
        if (cached < 0) {
            cached = (byte) (RequestHeaderSupport.isWebSocketUpgrade(this) ? 1 : 0);
            wsUpgradeCache = cached;
        }
        return cached == 1;
    }
    /**
     * 覆写默认判定：解析后首次调用时计算并缓存，之后退化为一次字段读。
     *
     * @return true 表示客户端允许保持长连接
     */
    @Override
    public boolean isKeepAlivePreferred() {
        byte cached = keepAliveCache;
        if (cached < 0) {
            cached = (byte) (RequestHeaderSupport.isKeepAlivePreferred(this) ? 1 : 0);
            keepAliveCache = cached;
        }
        return cached == 1;
    }
    @Override
    public HttpHeader getHeaders() {
        HttpHeader h = HttpHeader.create();
        headers.forEach(h::add);
        return h;
    }
    @Override public Map<String, String> getParams() {
        // 查询参数在每个请求中被 UrlMapping / 参数解析 / 业务代码反复读取，
        // 原实现每次调用都重新 split + URLDecode（一次请求可达 5~10 次）。
        // Keep-Alive 下同一 request 实例会被 resetForNextRequest 复用，故缓存随重置失效。
        Map<String, String> cached = this.paramsCache;
        if (cached != null) {
            return cached;
        }
        if (StringUtils.isEmpty(queryString)) {
            this.paramsCache = Map.of();
            return this.paramsCache;
        }
        Map<String, String> map = Wraps.linkedMap();
        // 索引切分代替 split("&")/split("=",2) 的正则与数组分配；分段语义与原实现一致
        // （空段跳过、首个 '=' 前为键、无 '=' 时值为空串），decode 与缓存口径不变
        {
            String qs = queryString;
            int start = 0;
            int len = qs.length();
            while (start <= len) {
                int amp = qs.indexOf('&', start);
                int end = amp < 0 ? len : amp;
                if (end > start) {
                    int eq = qs.indexOf('=', start);
                    if (eq < 0 || eq > end) {
                        map.put(decode(qs.substring(start, end)), "");
                    } else {
                        map.put(decode(qs.substring(start, eq)),
                                decode(qs.substring(eq + 1, end)));
                    }
                }
                if (amp < 0) {
                    break;
                }
                start = amp + 1;
            }
        }
        Map<String, String> resolved = Map.copyOf(map);
        this.paramsCache = resolved;
        return resolved;
    }
    @Override public String getParam(String name) { return getParams().get(name); }
    @Override public String getContentType() { return headers.get("content-type"); }
    @Override public long getContentLength() {
        long len = contentLengthCache;
        if (len == Long.MIN_VALUE) {
            String cl = headers.get("content-length");
            if (cl == null) {
                len = -1;
            } else {
                try {
                    len = Long.parseLong(cl);
                } catch (NumberFormatException e) {
                    len = -1;
                }
            }
            contentLengthCache = len;
        }
        return len;
    }
    /** 共享空请求体(避免每次返回新分配的空数组) */
    private static final byte[] EMPTY_BODY = new byte[0];
    @Override public byte[] getBody() {
        if (streamed) {
            throw new IllegalStateException("请求体已流式（" + bodyRemaining + " 字节未读），请使用 getBodyStream()");
        }
        if (body != null) {
            return body;
        }
        ByteBuffer view = bodyView;
        if (view != null) {
            ByteBuffer copy = view.duplicate();
            byte[] data = new byte[copy.remaining()];
            copy.get(data);
            body = data;
            return data;
        }
        return EMPTY_BODY;
    }
    @Override public ByteBuffer getBodyView() { return bodyView; }
    @Override public String getBodyString() {
        byte[] bytes = getBody();
        return bytes.length == 0 ? "" : new String(bytes, resolveCharset());
    }
    @Override public InputStream getInputStream() { return streamed ? getBodyStream() : new ByteArrayInputStream(getBody()); }

    @Override public boolean isBodyStreamed() {
        return streamed;
    }

    @Override public InputStream getBodyStream() {
        return streamed ? bodyChannel.newStream() : getInputStream();
    }
    /** 远端地址缓存：地址与连接一一绑定且连接生命周期内不变，首次解析后复用 */
    private String remoteAddressCache;
    /** 远端端口缓存：同 {@link #remoteAddressCache}，Integer 仅作「已解析」标记 */
    private Integer remotePortCache;
    @Override public String getRemoteAddress() {
        String cached = remoteAddressCache;
        if (cached != null) {
            return cached;
        }
        String resolved = resolveRemoteAddress();
        remoteAddressCache = resolved;
        return resolved;
    }
    @Override public int getRemotePort() {
        Integer cached = remotePortCache;
        if (cached != null) {
            return cached;
        }
        int resolved = resolveRemotePort();
        remotePortCache = resolved;
        return resolved;
    }
    /**
     * 解析远端地址：优先使用预存地址(传输无关场景);否则从 channel 动态获取(NIO 场景)。
     *
     * <p>request 实例与 channel 一一绑定（仅在同一连接内经 resetForNextRequest 复用），
     * 解析结果按连接缓存：启用 Ip/Firewall/AccessLog 等过滤器时每请求都会取远端地址，
     * 不缓存则每次调用都经 {@code channel.getRemoteAddress()} 新分配 InetSocketAddress。</p>
     */
    private String resolveRemoteAddress() {
        if (remoteAddress instanceof InetSocketAddress inet) {
            return inet.getHostString();
        }
        try {
            SocketAddress sa = channel != null ? channel.getRemoteAddress() : null;
            if (sa instanceof InetSocketAddress addr) {
                return addr.getHostString();
            }
        } catch (IOException e) {
            log.debug("[nio] 获取远端地址失败，返回 unknown: {}", e.getMessage());
        }
        return "unknown";
    }
    /** 解析远端端口，缓存口径与 {@link #resolveRemoteAddress()} 一致 */
    private int resolveRemotePort() {
        if (remoteAddress instanceof InetSocketAddress inet) {
            return inet.getPort();
        }
        try {
            SocketAddress sa = channel != null ? channel.getRemoteAddress() : null;
            if (sa instanceof InetSocketAddress addr) {
                return addr.getPort();
            }
        } catch (IOException e) {
            log.debug("[nio] 获取远端端口失败，返回 0: {}", e.getMessage());
        }
        return 0;
    }
    @Override public Map<String, Object> getAttributes() {
        Map<String, Object> attrs = attributes;
        if (attrs == null) {
            attrs = new ConcurrentHashMap<>();
            attributes = attrs;
        }
        return attrs;
    }
    @Override public Object getAttribute(String name) {
        Map<String, Object> attrs = attributes;
        return attrs == null ? null : attrs.get(name);
    }
    @Override public void setAttribute(String name, Object value) { getAttributes().put(name, value); }
    @Override public Map<String, String> getFormData() {
        Map<String, String> cached = formDataCache;
        if (cached != null) {
            return cached;
        }
        Map<String, String> resolved = resolveFormData();
        formDataCache = resolved;
        return resolved;
    }

    private Map<String, String> resolveFormData() {
        String ct = getContentType();
        if (ct == null) {
            return Collections.emptyMap();
        }
        String lower = ct.toLowerCase();
        if (lower.startsWith("application/x-www-form-urlencoded")) {
            String bodyStr = getBodyString();
            if (bodyStr.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, String> form = Wraps.linkedMap();
            // 索引切分代替 split("&")/split("=",2)（分段语义不变：空段跳过、首个 '=' 前为键、无 '=' 值为空串）
            {
                String bs = bodyStr;
                int start = 0;
                int len = bs.length();
                while (start <= len) {
                    int amp = bs.indexOf('&', start);
                    int end = amp < 0 ? len : amp;
                    if (end > start) {
                        int eq = bs.indexOf('=', start);
                        if (eq < 0 || eq > end) {
                            form.put(decode(bs.substring(start, end)), "");
                        } else {
                            form.put(decode(bs.substring(start, eq)),
                                    decode(bs.substring(eq + 1, end)));
                        }
                    }
                    if (amp < 0) {
                        break;
                    }
                    start = amp + 1;
                }
            }
            return Map.copyOf(form);
        }
        if (lower.startsWith("multipart/form-data")) {
            MultipartParser parser = ServiceProvider.of(MultipartParser.class).getExtension("fileupload");
            if (parser != null) {
                return Map.copyOf(parser.parseFormFields(getBody(), ct));
            }
        }
        return Collections.emptyMap();
    }
    @Override public List<FormFile> getFiles() {
        List<FormFile> cached = filesCache;
        if (cached != null) {
            return cached;
        }
        String ct = getContentType();
        List<FormFile> resolved;
        if (ct == null || !startsWithIgnoreCase(ct, "multipart/form-data")) {
            resolved = Collections.emptyList();
        } else {
            MultipartParser parser = ServiceProvider.of(MultipartParser.class).getExtension("fileupload");
            resolved = parser == null ? Collections.emptyList() : List.copyOf(parser.parse(getBodyStream(), ct));
        }
        filesCache = resolved;
        return resolved;
    }

    /**
     * 解码
     * @param value 字符串
     * @return 返回值
    */
    /**
     * ASCII 大小写不敏感前缀判定（零分配；与 {@code s.toLowerCase().startsWith(prefix)} 等价，prefix 须为小写 ASCII）。
     */
    private static boolean startsWithIgnoreCase(String s, String prefixLower) {
        if (s == null || prefixLower == null || prefixLower.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < prefixLower.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            if (c != prefixLower.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private String decode(String value) {
        // 无转义直通：查询/表单键值绝大多数无 '%' 与 '+'，省一次 URLDecoder 全量扫描与分配；
        // 含转义字符才走解码，非法转义仍由 URLDecoder 抛错并由调用方按原语义处理
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' || c == '+') {
                return URLDecoder.decode(value, defaultCharset);
            }
        }
        return value;
    }
    /**
     * ASCII 大小写不敏感子串包含（零分配；语义与 {@code s.toLowerCase().contains(token)} 一致，
     * token 须为小写 ASCII）。
     */
    private static boolean containsIgnoreCase(String s, String token) {
        int tl = token.length();
        int sl = s.length();
        if (tl == 0) {
            return true;
        }
        if (tl > sl) {
            return false;
        }
        char first = token.charAt(0);
        for (int i = 0; i <= sl - tl; i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            if (c != first) {
                continue;
            }
            boolean match = true;
            for (int j = 1; j < tl; j++) {
                char cj = s.charAt(i + j);
                if (cj >= 'A' && cj <= 'Z') {
                    cj = (char) (cj + 32);
                }
                if (cj != token.charAt(j)) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return true;
            }
        }
        return false;
    }

    /**
     * 解析Charset
     * @return 字符集 对象
     */
    private Charset resolveCharset() {
        Charset cached = charsetCache;
        if (cached != null) {
            return cached;
        }
        Charset resolved = resolveCharsetSlow();
        charsetCache = resolved;
        return resolved;
    }

    private Charset resolveCharsetSlow() {
        String contentType = getContentType();
        if (contentType != null) {
            for (String part : contentType.split(";")) {
                String v = part.trim();
                if (v.regionMatches(true, 0, "charset=", 0, 8)) {
                    try {
                        return Charset.forName(v.substring(8).trim());
                    } catch (Exception ignored) {
                        return defaultCharset;
                    }
                }
            }
        }
        return defaultCharset;
    }
    /**
     * 获取 HTTP 协议版本(如 "HTTP/1.1"),供 Keep-Alive 判断使用。
     *
     * @return 协议版本字符串
     */
    public String getHttpVersion() {
        return httpVersion;
    }

    /**
     * 重置解析状态以复用同一实例处理 Keep-Alive 连接的下一条请求。
     * <p>保留行缓冲中未消费的数据(可能是 pipeline 的下一条请求前缀),
     * 仅清空已解析字段并将状态机归位。</p>
     */
    public void resetForNextRequest() {
        method = null;
        methodCache = null;
        wsUpgradeCache = -1;
        keepAliveCache = -1;
        uri = null;
        path = null;
        queryString = null;
        httpVersion = "HTTP/1.1";
        headers.clear();
        body = null;
        bodyView = null;
        bodyLength = 0;
        attributes = null;
        paramsCache = null;
        contentLengthCache = Long.MIN_VALUE;
        charsetCache = null;
        formDataCache = null;
        filesCache = null;
        // 重置状态机(保留缓冲中未消费的数据,供 Keep-Alive 下一条请求复用)
        parseState = ParseState.REQUEST_LINE;
        bodyRemaining = 0;
        chunked = false;
        chunkRemaining = 0;
        chunkHeaderPending = false;
        // 流式请求体状态按请求重置（streamBodyEnabled/threshold 由服务器在下一请求前重设）
        streamed = false;
        bodyChannel = null;
    }
}

