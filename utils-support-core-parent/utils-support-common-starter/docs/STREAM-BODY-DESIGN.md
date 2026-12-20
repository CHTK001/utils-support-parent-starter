# 流式请求体设计（STREAM-BODY）

> 状态：S2（NIO）已完成，S3 全部实现已落地（Netty / Vert.x / JDK，2026-12-18~19），AIO 已尝试并回退；**S4（multipart 流式落盘）已完成（2026-12-19）**。
> 关联：`ServerRequest#getBody()/getBodyView()/getInputStream()`、`NioHttpServer`、`AioHttpServer`、`NettyHttpServer`、`VertxHttpServer`。

## 1. 问题与现状

- 所有实现对请求体都**全量物化**：`getBody()` 一次性给出 `byte[]`，超过 `ServerSetting#maxRequestSize` 直接 413。
- `getInputStream()` 目前是 `new ByteArrayInputStream(getBody())`——**看起来是流，实际已整块在内存**。
- multipart（`getFiles()`）同样把整个报文缓冲后再解析。
- 后果：大上传（几十 MB）要么被 413 拒绝，要么把 `maxRequestSize` 调大到危险值；内存峰值与请求体大小线性相关，且必须整块在手才能开始处理。

## 2. 目标 / 非目标

**目标**

1. 大请求体**不整块进内存**：handler 能在字节到达过程中就处理（落盘、转发、计算摘要）。
2. 保持现有 API 语义不变：不调用新 API 的代码行为完全不变。
3. 有明确背压：消费慢时**停止从 socket 读**，而不是无限缓冲。

**非目标**

- HTTP/2 流级背压、chunked 多段并行消费。
- 把请求体流式转发到上游代理（代理族已有自己的中继实现，不走这里）。

## 3. API 设计

在 `ServerRequest` 增加默认方法（**默认实现即「全量流」，向后兼容**）：

```java
/** 请求体流：只读一次，消费即释放；调用后 getBody() 不可再用（见契约）。 */
default InputStream getBodyStream() { return new ByteArrayInputStream(getBody()); }

/** 该请求的体是否走了流式（调用方据此决定是否还能用 getBody()）。 */
default boolean isBodyStreamed() { return false; }
```

**multipart 流式落盘（S4）新增 API**：

```java
// MultipartParser：流式入口（default 实现 = readAllBytes 后走 parse(byte[])，未实现流式的解析器行为不变）
default List<FormFile> parse(InputStream in, String contentType) { ... }

// FormFile：新增 file 组件 + 4 参兼容构造器 + getSize()
public record FormFile(String fieldName, String fileName, String contentType, byte[] data, File file) {
    public FormFile(String fieldName, String fileName, String contentType, byte[] data) { ... } // 旧调用不变
    public byte[] getData() { ... } // data==null 时从 file 懒加载
    public long getSize() { ... }   // data.length 或 file.length()
}
```

**契约（写进 javadoc，必须显式）**

- `getBodyStream()` 只在 handler 内有效；handler 返回后服务器会关闭它。
- 消费完毕并 `close()` 后，连接**可以**继续 keep-alive（服务端会把剩余未读字节读空丢弃，最多 `bodyDrainLimit`）。
- 未读完就返回/关闭 → 服务端**丢弃剩余体并关闭连接**（不做 keep-alive），避免把下一个请求的头当成体。
- `getContentLength()` 在流式下仍是声明长度（可能未知，chunked 时为 -1）。

## 4. 实现（以 NIO 为第一落点）

`NioHttpServer` 的读写模型不变，只增加「体通道」：

1. `ConnectionState` 增加 `BodyChannel bodyChannel`（有界环形队列：`segmentCount=8`、`segmentSize=8KB`，总上限 64KB），含 `finished`/`error` 标志。
2. 解析器在**头解析完成**时判断：`setting.isStreamBody()` 且 `bodyRemaining > setting.getStreamBodyThreshold()` → 置 `STREAM` 态，不再走 `body` 数组累积；`feed` 只做 `bodyChannel.offer(bytes)`。
3. `offer` 满时**摘除 `OP_READ`**（背压），worker 消费掉一段后由 worker 重新挂上并 `wakeup()`。
4. worker 侧 `getBodyStream()` 返回的 `InputStream.read()`：队列有数据就返回；为空且未结束 → `LockSupport.park()`；结束 → EOF；异常 → `IOException`。
5. 断链/读超时 → `bodyChannel.fail(e)`，流上抛出，handler 能感知「对端中途断开」。
6. handler 返回时收尾：
   - 已读完 → 正常 keep-alive；
   - 未读完且剩余 ≤ `bodyDrainLimit`（默认 64KB）→ 读空丢弃后 keep-alive；
   - 否则 → `Connection: close`。

### 4.1 Netty（2026-12-18 落地，S3 第一步）

`NettyHttpServer` 用**分流器在聚合器之前接管** `HttpContent`，超阈值流式请求完全不落 `HttpObjectAggregator`（聚合器保留给未命中路径，默认行为不变）：

1. pipeline 只加 `HttpServerCodec`，`HttpStreamSplitHandler` 插在聚合器之前：收到 `HttpRequest` 时按 `len = getContentLength(req, 0)` 与 `setting.isStreamBody()/getStreamBodyThreshold()` 判断——命中则 `begin()` 接管，否则 `fireChannelRead` 透传聚合器。
2. `begin()` 造一个只带头的空 `DefaultFullHttpRequest` 给 `NettyServerRequest` 复用头解析，`enableBodyStream(8)` 建 `BodyChannel`，`streamActive=true`（volatile，管线化守卫），随后 `executor.execute` 在虚拟线程跑 handler（handler 会阻塞读流）。
3. 事件循环线程把后续每个 `HttpContent` 经 `onContent` 投递：`bodyChannel.offerBytes(chunk)` 成功即释放该段；不通（队列满）则 `content.retain()` 进 `ArrayDeque` FIFO 暂存并 `setAutoRead(false)` 停读（背压），累计字节超过 `MAX_PENDING_BYTES`（64 MB）→ `failBodyStream` + 关连接（慢消费者保护）。
4. 消费方腾空后 `BodyChannel.onSpaceAvailable` 回调在事件循环上执行 `drain()`：按序补投全部 pending、必要时补 `finishBodyStream()`、再 `setAutoRead(true)` 恢复读。
5. 体收完（`LastHttpContent`）→ `finishBodyStream()`；断链/异常 → `failBodyStream(e)`，流上抛 `IOException`。
6. 收尾一致：`NettyServerResponse.bindBodyOwner(request)` 让响应头写定时按 `isBodyStreamed() && !isBodyConsumed()` 复判 keep-alive（体未读完必须 `Connection: close`）；worker finally 里 `isBodyConsumed()` 为 false 则 `ctx.close()`，并复位 `streamActive`。

### 4.2 Vert.x（2026-12-18 落地，S3 第二步）

`VertxHttpServer` 在 `BodyHandler` 之前挂一条**独立的前置 Route** 接管 `Buffer` 流（聚合器路径原样保留给未命中请求）：

1. `createRouter()` 里 `if (setting.isStreamBody())` 才注册 `streamRoute`（`router.route(contextPath + "/*")` 或 `router.route()`）。**必须独立 Route**：Vert.x 禁止同一条 Route 上 USER handler 位于 BODY handler 之前（`Cannot add [BODY] handler to route with [USER] handler`）。
2. `startStreamRequest(req)` 判定：`Content-Length` 已知且 `> streamBodyThreshold`、非 `multipart/*`、非 WebSocket 升级。未命中 `ctx.next()` 交给原 `BodyHandler` 路由，行为不变。
3. 命中则 `req.pause()` → 造 `VertxServerRequest(req, (Buffer) null)` + `enableBodyStream(8)` → `req.handler(buffer -> state.enqueue(buffer.getBytes()))` + `req.endHandler(state::end)` + `req.exceptionHandler(state::fail)` → 虚拟线程跑 `state.handle()`（handler 阻塞读流，不能占 event loop）。
4. **`pause()` 之后必须立即 `state.drain()`**：没有这次启动，流永远不会 `resume()`，请求体永不投递（消费者死等）。
5. 背压：`Buffer` 按 64 KB 切片进 FIFO `pending`（Vert.x 的分片可能远大于读缓冲，不切片背压无意义）；`BodyChannel.offer` 失败即 `req.pause()`；`onSpaceAvailable → runOnLoop(drain)` 回该连接 event loop 按序补投后 `req.resume()`。`MAX_PENDING_BYTES = 64 MB` 超限 `fail` + 关连接。
6. 收尾：`VertxServerResponse.bindBodyOwner(request)` 使 `endVertx()` 在 `isBodyStreamed() && !isBodyConsumed()` 时写 `Connection: close`；体未读完必须**等 `lastWrite()` 完成**再 `req.connection().close()`——`out.end()` 是异步的，写完前关连接会把响应冲掉（客户端只看到 EOF）。
7. fast-path（`-Dplugin.vertx.http.fast-path=true`）在 `req.body()` 之前同样先 `startStreamRequest(req)`，避免绕过流式。

### 4.3 JDK `com.sun.net.httpserver`（2026-12-19 落地，S3 第三步）

这一实现与前三个的**前提不同**：`HttpExchange#getRequestBody()` 返回的本来就是从 socket 增量读取的阻塞流，没有「聚合器」需要绕开。所以流式的实质是「**禁止整块物化 + 追踪消费态**」：

1. `JdkHttpServer.handleExchange` 按 `shouldStreamBody(exchange)` 判定：`setting.isStreamBody()` + `Content-Length` 已知且 `> streamBodyThreshold` + 非 `multipart/*`。命中则 `HttpServerRequest.enableBodyStream()`。
2. `HttpServerRequest` 流式下 `getBody()` 抛 `IllegalStateException`，`getBodyStream()` **与 `getInputStream()`** 都把 `exchange.getRequestBody()` 包进 `TrackingInputStream` 返回（**真流，边读边处理**）。
3. `TrackingInputStream` 只做两件事：累计字节超 `maxRequestSize` 抛 `IllegalArgumentException`；读到 EOF 置 `eof` 供 `isBodyConsumed()` 判定。**不需要 `BodyChannel`、背压与续读**——阻塞式流天然背压（读多少给多少）。
4. `HttpServerResponse.bindBodyOwner(request)`：`complete()` 里 `sendResponseHeaders` **之前**按 `isBodyStreamed() && !isBodyConsumed()` 复判写 `Connection: close`。
5. 未读完就返回时 JDK 自身会在 exchange 结束时关闭连接，配合上面的头复判，客户端不会把残体当成下一条请求。

### 4.4 S4：multipart 流式落盘（2026-12-19 落地，阈值落盘 + 向后兼容）

**目标**：`getFiles()` 不再把每个文件整块缓冲成 `byte[]`——超过阈值（默认 1 MiB，`-Dplugin.multipart.spill-threshold` 覆盖）的文件部分在解析过程中直接写临时文件；小文件仍驻内存。`FormFile` 增加可选磁盘路径组件，`getData()` 在有盘时懒加载，存量调用一行不改。

1. **`FormFile` 变为 5 组 record（`fieldName/fileName/contentType/data/file`）**：新增 `file` 组件；保留 4 参构造器（`data` 形态）完全兼容旧调用。`getData()` 在 `data == null` 且 `file` 存在时从磁盘懒加载；`getSize()` 同理取 `data.length` 或 `file.length()`。
2. **`MultipartParser` 新增流式入口 `parse(InputStream, contentType)`（default 方法）**：默认实现 `readAllBytes` 后走 `parse(byte[], ct)`——未实现流式的解析器（如 JDK 内存版）行为与既有全量路径完全一致。
3. **`ApacheMultipartParser`（SPI `fileupload`）实现真流式**：按 `DiskFileItemFactory` 建 `RequestContext`（`getContentLength() == -1`，流式未知长度）逐部分读 `FileItemInput#getInputStream()`；`spillOrBuffer` 单文件部分先驻内存、累计超过 `SPILL_THRESHOLD` 即转入临时文件（`java.io.tmpdir`，可用 `-Dplugin.multipart.spill-dir` 覆盖），此后直接写盘不再进内存。`parse(byte[], ct)` 委托流式入口。`parseFormFields` 保持 byte[] 形态（表单字段路径不变）。
4. **服务端 `getFiles()` 统一走 `parse(getBodyStream(), ct)`**：NIO / JDK 改流式入口；Vert.x / Quarkus 的上传本就由 `BodyHandler` 落盘，改为**直接构造 file-backed `FormFile`**（不再 `readAllBytes` 进内存）；Armeria 保持其 `preferredParser()`（jdk 内存解析器，无落盘）。

**边界（实测确认，非回归）**：`NettyServerRequest` 没有 `getFiles()`/`getFormData()`（Netty HTTP 侧 multipart 本就不装配，不在 S4 范围）；Armeria 走 jdk 内存解析器，大文件也不落盘（S4 不改其解析器契约）。

## 5. 开关与阈值

- `ServerSetting#streamBody`（默认 **false**）：总开关。
- `ServerSetting#streamBodyThreshold`（默认 1 MiB）：小于该值的请求体仍走现有全量路径——小请求全量更快、也不用改 handler。
- 开启后，超过阈值的请求 `getBody()` 抛 `IllegalStateException("请求体已流式，请使用 getBodyStream()")`，**不允许**静默返回半个体。

## 6. 分期

| 期 | 内容 | 验收 |
|---|---|---|
| S1 | `ServerRequest` 加 `getBodyStream()/isBodyStreamed()` 默认方法（等价现状） | 编译 + 探针批无变化 |
| S2 | NIO 流式读（上面 4 的 1~6） | `StreamUploadProbe` 内存目标 **PASS**；`StreamContractProbe` 契约 **3/3**（见 §7.1）。`streamBody` 默认 false |
| S3 | AIO / JDK / Netty / Vert.x 适配（Vert.x 有 `request.body()` 增量 API，Netty 有 `HttpContent`） | 各实现同一探针。**Netty / Vert.x / JDK 均已完成（2026-12-18~19）**：各 1 MiB 探针 `ok=true`、8×64MiB 小堆 8/8、契约 3/3（见 §7.2 / §7.3 / §7.4）；**AIO 已尝试并回退**（读模型重构，见 §6） |
| S4 | multipart 流式落盘（`getFiles()` 不再整块缓冲） | **已完成（2026-12-19）**：`perf.S4MultipartProbe` 解析器直测 + 五服务端回环（nio/jdk/armeria/quarkus/vertx）全 PASS（见 §7.6） |

## 7. 验收探针（S2 的最低标准）

`perf.StreamUploadProbe`：

1. 208KB / 1MiB / 64MiB 三段，handler 边收边算 SHA-256 并落盘；
2. 断言：落盘字节数 == `Content-Length`、摘要与客户端一致、**服务端 RSS 峰值不随体积线性增长**（64MiB 比 1MiB 增幅 < 8MiB）；
3. 中途断链（客户端发一半即 RST）：流上必须抛 `IOException`，不挂死；
4. 流读完后的 keep-alive：同连接再发一个普通请求必须 200；
5. 未读完就返回：服务端必须回 `Connection: close` 并关闭，不把下一个请求当体。

### 7.1 S2 实测结果（2026-12-17）

| 项 | 实测 | 说明 |
|---|---|---|
| 1 + 2（字节数、摘要） | **PASS** | 1 MiB 与 64 MiB 各跑流式/全量：服务端字节数 == 发送字节数，客户端 / 服务端 / 回写三方 SHA-256 一致；流式下 `getBody()` 抛 `IllegalStateException` |
| 2（内存不随体积线性增长） | **改为更强的判别并 PASS** | 采样堆峰值会被「8 KiB 分段的分配 churn」污染（流式实测峰值反而高于全量），不可作判据。改用 **小堆 + 并发**：8 并发 × 64 MiB、`-Xmx96m` —— 流式 **8/8 成功**；全量 **1/8**，且 `-XX:+ExitOnOutOfMemoryError` 下 JVM 直接输出 `Terminating due to java.lang.OutOfMemoryError: Java heap space` |
| 3（中途 RST 抛 `IOException`） | **PASS** | `perf.StreamContractProbe` c3：客户端发 128 KiB 后 `SO_LINGER(0)` 强制 RST，handler 收到 `IOException`，服务端仍健康（新连接 200） |
| 4（流读完后 keep-alive） | **PASS** | c4：流式体读完后同一连接发 `GET /ping` 得 `200 ... pong` |
| 5（未读完 → `Connection: close`） | **PASS** | c5：handler 只读 8 KiB 就返回 → 响应头 `Connection: close`，连接随即关闭（`read()` 返回 EOF） |

> c5/c3 是两条不同的缺陷，都已修：① **响应头先于业务判定**——头在 handler 内 `resp.end()` 就序列化，`bodyLeft` 之后才算进 `st.keepAlive` → 「头说 keep-alive、实际关连接」，修法 `NioServerResponse#setBodyOwner(request)` + 头序列化时按 `req.isBodyStreamed() && !req.isBodyConsumed()` 复判（快路径 `buildEchoHeader` 同步降级）；② **`r==2` 派发时残留体搁浅**——`onSpaceAvailable` 原先只在「暂停背压」时注册，而 `r==2` 之后先出现的是「读缓冲里有残留」而不是「暂停」，残留字节无人喂 → handler 饿死并把对端 RST 一起吞掉（c3 就是这个形态）。修法 = `r==2` 无条件 `attachBodyPump` + 就地 `pumpBodyOnLoop` + 仍背压才暂停。
>
> **探针口径**：c3 必须「先发头 → 等 handler 启动 → 再发体 → 再 RST」。若头体连发，RST 可能早于解析到达，那时没有 handler 可通知，属正常时序（旧版因此 5/8 假红）。断言要同时看 `handlerDone`，否则区分不了「没启动」和「启动后永久阻塞」。c5 的首段长度取决于读缓冲当时大小（实测 8064 而非 8192），只断言「读到正数」。

### 7.2 S3 第一步实测结果：Netty（2026-12-18）

| 项 | 实测 | 说明 |
|---|---|---|
| 1 MiB 真流式 | **PASS** | `perf.StreamUploadProbe 1048576 true 1 netty` → `ok=true`、`bodyContract=true`（流式下 `getBody()` 抛 `IllegalStateException`，证明走了流式通道而非全量） |
| 64 MiB 单请求 | **PASS** | 流式与全量各 1 请求均通过 |
| 内存不随体积线性增长 | **PASS** | 8 并发 × 64 MiB + `-Xmx96m`：流式 **8/8**；全量 **0/8**（服务端体系 OOM，客户端看到 `SocketException: 远程主机强迫关闭`） |
| c3 中途 RST | **PASS** | `StreamContractProbe netty` 3/3，含「RST → 流读 `IOException` + `handlerDone=true` + 新连接 200」 |
| c4 读完 keep-alive | **PASS** | 3/3 内含「流读完后同连接 `GET /ping` → `pong`」 |
| c5 未读完 → close | **PASS** | 3/3 内含「handler 只读部分 → `Connection: close` + 连接关闭（EOF）」 |

> **同修六个真实缺陷**：① `streamActive` 从没置 true（管线化守卫死代码）→ `begin()` 置位 + worker finally 复位 + `volatile`；② 背压 `pending` 单块被同批第二块覆盖（丢 chunk + retain 泄漏）→ `ArrayDeque` FIFO + `pendingBytes` + `MAX_PENDING_BYTES`（64 MB）积压上限；③ `drain()` 只补投最后一段 → 按序补投全部；④ `release(...)` 是兄弟内部类私有方法访问不到（HEAD 里的流式代码**从未编译过**）→ 上提为外层；⑤ `content.retain()` 返回 `HttpContent` 不能赋 `ByteBuf` → `content.content().retain()`；⑥ 响应头未复判流式体消费态 → `NettyServerResponse.bindBodyOwner` + keep-alive 复判（与 NIO `setBodyOwner` 同口径）。

### 7.3 S3 第二步实测结果：Vert.x（2026-12-18）

| 项 | 实测 | 说明 |
|---|---|---|
| 1 MiB 真流式 | **PASS** | `perf.StreamUploadProbe 1048576 true 1 vertx` → `ok=true`、`bodyContract=true`（流式下 `getBody()` 抛 `IllegalStateException`） |
| 64 MiB 单请求 | **PASS** | 流式与全量各 1 请求均通过 |
| 内存不随体积线性增长 | **PASS** | 8 并发 × 64 MiB + `-Xmx96m`：流式 **8/8**；全量 **0/8**（服务端 JVM 直接 `java.lang.OutOfMemoryError: Java heap space`） |
| c3 中途 RST | **PASS** | `StreamContractProbe vertx` 3/3，含「RST → 流读 `SocketException` + `handlerDone=true` + 新连接 200」 |
| c4 读完 keep-alive | **PASS** | 3/3 内含「流读完后同连接 `GET /ping` → `pong`」 |
| c5 未读完 → close | **PASS** | 3/3 内含「handler 只读部分 → `Connection: close` + 连接关闭（EOF）」 |
| 默认关闭回归 | **PASS** | `1048576 false 1 vertx` → `ok=true`（`streamBody=false` 走 BodyHandler 全量路径，行为不变） |

> **Vert.x 落地要点**（§4.2）：① 独立前置 `streamRoute`（仅 `streamBody` 开启时注册）在 `BodyHandler` 之前判定——**Vert.x 禁止同一条 Route 上 USER handler 在 BODY handler 之前**（`Cannot add [BODY] handler to route with [USER] handler`，首版同 Route 挂直接启动失败）；未命中 `ctx.next()` 交回 BodyHandler。② `req.pause()` → `req.handler(Buffer→byte[])` + `req.endHandler` + `req.exceptionHandler`，`BodyChannel` 复用 NIO 的；`onSpaceAvailable → runOnLoop(drain)` 回事件循环补投并 `req.resume()`。③ **`pause()` 之后必须有一次 `drain()` 启动流**——首版没人 resume，请求体永不投递、消费者死等（探针 `resp=` 为空的根因之一）。④ Buffer 按 64 KB 切片进 FIFO（Vert.x 的分片可能远大于读缓冲，不切片背压无意义），`MAX_PENDING_BYTES=64MB` 超限 fail+close。⑤ `endVertx()` 的 `out.end()` 是**异步**的：未读完时必须等 `lastWrite()` 完成再 `req.connection().close()`，否则响应被 close 冲掉（客户端只看到 EOF）。⑥ fast-path（`handleFastRequest`）同样在 `req.body()` 之前接 `startStreamRequest`。


### 7.4 S3 第三步实测结果：JDK（2026-12-19）

| 项 | 实测 | 说明 |
|---|---|---|
| 1 MiB 真流式 | **PASS** | `perf.StreamUploadProbe 1048576 true 1 jdk` → `ok=true`、`bodyContract=true`（流式下 `getBody()` 抛 `IllegalStateException`） |
| 64 MiB 单请求 | **PASS** | 流式单请求通过 |
| 内存不随体积线性增长 | **PASS** | 8 并发 × 64 MiB + `-Xmx96m`：流式 **8/8**；全量 **0/8**（服务端 `OutOfMemoryError: Java heap space`） |
| c3 中途 RST | **PASS** | `StreamContractProbe jdk` 3/3，含「RST → 流读 `SocketException` + `handlerDone=true` + 新连接 200」 |
| c4 读完 keep-alive | **PASS** | 3/3 内含「流读完后同连接 `GET /ping` → `pong`」 |
| c5 未读完 → close | **PASS** | 3/3 内含「handler 只读部分 → `Connection: close` + 连接关闭（EOF）」 |

### 7.5 S2 落地过程中踩到的两个真实根因

1. **`feed()` 顶部有一条快速路径绕过了流式分支**：「BODY 阶段直接从 `data` 拷进 `body` 数组」在 `switch (parseState)` 之前，导致体被物化且 `feedStreamBody` 从不被调用。定位靠 `-Dstream.debug=true` 打出 `[nio] feed r=2 ... consumed=false` 之后**没有任何 `[stream] offer`**。修法：该快速路径在 `streamed` 时改走 `feedStreamBody(data)`。
2. **背压后没有人再喂读缓冲残留**：队列满时 `feedStreamBody` 返回 0，未喂字节留在 `st.readBuf`（`buf.compact()` 保留），而此时客户端已把余量全部写进内核、不再产生可读事件 → 解析停在 1 MiB。修法：`BodyChannel.setOnSpaceAvailable` 只做「置 `bodyPumpQueued` + 入 `rearmReadQueues` + `wakeup`」，由**事件循环**线程执行 `pumpBodyOnLoop`（`st.readBuf` flip → `feed` → compact）补喂；仍有残留则保持暂停，喂空则恢复 `OP_READ`。**worker 线程不得直接操作解析器。**

### 7.6 S4 实测结果：multipart 流式落盘（2026-12-19）

`perf.S4MultipartProbe all`（2 MiB 大文件 + 8 B 小文件 + 表单字段，`-Xmx384m`）全部 PASS：

| 项 | 实测 | 说明 |
|---|---|---|
| 解析器直测落盘 | **PASS** | `ServiceProvider.of(MultipartParser).getExtension("fileupload").parse(InputStream, ct)`：2 MiB 文件 `raw=false,file=yes,size=2097152` 且 `getData()` 懒加载 SHA-256 与客户端一致；小文件 `raw=true,file=no` 驻内存 |
| 解析器表单字段 | **PASS** | `parseFormFields` 仍返回表单字段（`title=metadata`） |
| 4 参兼容构造器 | **PASS** | `new FormFile(name,file,ct,data)` 可用、`getSize()` 正确 |
| nio / jdk 回环 | **PASS** | `getFiles()` 走 `getBodyStream()`：大文件 file-backed、小文件驻内存、表单字段不丢 |
| armeria 回环 | **PASS** | `preferredParser()`=jdk 内存解析器 → 大文件也驻内存（S4 契约不变，非回归） |
| quarkus / vertx 回环 | **PASS** | BodyHandler 落盘：大/小文件均 file-backed，内容懒加载一致 |
| 17 组回归 | **`BAD_GROUPS=0`** | `temp/dl-prod-run-s4.ps1`（含 `form/upload/nio-form-files/jdk-form-files/armeria-form-files/quarkus-form-files/s4-multipart`） |
| netty | 不适用 | `NettyServerRequest` 无 multipart 装配（既有缺口） |

**运行时 classpath 坑**：fileupload2 落盘的 `DiskFileItemFactory` 依赖 commons-io 的 `AbstractStreamBuilder.getPath()`（2.15+），且探针 `lib/` 缺 commons-io / fileupload2 / vertx-web / jakarta——运行时这些 jar 必须**排在 `lib\*` 之前**（commons-io 用项目管理的 2.22.0），否则 `NoSuchMethodError: DiskFileItemFactory$Builder.getPath()`，`parser-direct` 第一步就崩。

## 8. 已知风险

- 摘/挂 `OP_READ` 的时机必须与 `inWorker`/`readCleared` 同锁（`synchronized (key)`），否则会重演「读兴趣丢失 → 连接停摆」的老问题。
- worker 在 `read()` 里 park 时，必须能被 `stop()` 打断（`closeConn` 时 `fail(e)` + `unpark`）。
- chunked 请求体的**长度未知**，S2 先只支持 `Content-Length` 已知的场景，chunked 继续走全量路径（S4 再处理）。
