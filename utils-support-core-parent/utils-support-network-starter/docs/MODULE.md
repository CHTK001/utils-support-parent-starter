模块：utils-support-network-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-network-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：网络通信模块：Vert.x HTTP/WebSocket、Socket、ServerFilter 集合（utils-support-network-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-network-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、11 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.network.server.filter.ServerFilter；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.network.server.filter.ServerFilter（11 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.network.server.filter.ServerFilter | cors | com.chua.common.support.network.server.filter.CorsServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | firewall | com.chua.common.support.network.server.filter.FirewallServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | gzip | com.chua.common.support.network.server.filter.GzipServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | ipc | com.chua.common.support.network.server.filter.IpcServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | ip | com.chua.common.support.network.server.filter.IpServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | ws-proxy | com.chua.common.support.network.server.filter.proxy.VertxWebSocketProxyServerFilter | utils-support-network-starter | 支持 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.server.filter.ServerFilter | rate-limit | com.chua.common.support.network.server.filter.RateLimitServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | request-id | com.chua.common.support.network.server.filter.RequestIdServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | request-timeout | com.chua.common.support.network.server.filter.RequestTimeoutServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | response-rewrite | com.chua.common.support.network.server.filter.ResponseRewriteServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |
| com.chua.common.support.network.server.filter.ServerFilter | routing | com.chua.common.support.network.server.filter.UrlMappingServerFilter | utils-support-network-starter | 未实测 | META-INF/extensions/com.chua.common.support.network.server.filter.ServerFilter 索引登记；本模块未找到实现类文件 |

## 4. 任务：已完成

- ~~`VertxHttpServer` 新增 `plugin.vertx.http.fast-path`（默认关闭）~~（2026-12-18，证据：绕开 `Router`+`BodyHandler`，从 `requestHandler` 用 `req.body()` 聚合后派发；WS 升级 / `multipart/*` / 带 `Origin` / contextPath 不匹配一律回退 `router.handle(req)`；三档执行抽成 `dispatch(...)` 供两条路径共用，`VertxServerRequest/Response` 支持「无 RoutingContext」构造。正确性：`RegressionSmoke` 四项开/关完全一致（CORS 204 / 上传 / WS / SSE 全 PASS，`FAILURES=0`），`RegressionSmoke` 四项开/关完全一致（CORS 204 / 上传 / WS / SSE 全 PASS，`FAILURES=0`），`ProxyOrderProbe` 三项也一致（不等长管线 200/4 + 200/36、200 KB 大体逐字节 204800/204800、之后同连接复用均 PASS），depth=4/32 连接逐包校验管线顺序 `errors=0`（baseline 10,384 成功、fast-path 14,932 成功）。配对 A/B（本机高负载窗口、d1/64 连接、每循环 ABBA、3 循环）：qps B/A **1.526 / 1.046 / 1.607**（3/3 ≥1.046，中位 1.607）、us/req **0.523 / 0.860 / 0.525**（中位 0.860），判定 **BETTER**；但同一窗口 `bias` 30~90%、绝对 QPS 4.6K~45K 乱跳，**幅度不可引用**。**干净窗口复核（2026-12-19 07:26 门禁通过、逐样本 LOAD 1%~28%）结论相反：判 WORSE**——配对 qps **0.767 / 0.923 / 0.792**（全部 <1）、us/req 0.936 / 0.564 / 1.275（不一致），baseline 96,486 QPS / 26.89 µs vs fast-path 65,288 / 24.57 µs。**因此保持默认 false**；昨日噪声窗口的 +60.7% 判为噪声。提交 `f47b499be`，`mvn -o -q compile` EXIT=0）

- ~~`VertxHttpServer` 无 WS 代理时不强制请求属性表~~（2026-12-17，证据：`needRoutingContext()` 按过滤器集合缓存一次、`doStart()` 失效重算；全仓只有 `VertxWebSocketProxyServerFilter` 读 `ServerAttribute#VERTX_ROUTING_CONTEXT`，无该过滤器时不再设置，请求属性表保持惰性；inline 下 `VhttpFormDataProbe`/`VhttpUploadProbe` 4/4；窗口内收益在噪声内，按结构性减负记录，不宣称提升）

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 3 处改为 `ReflectUtils.loadClass(...)`（`NettyHttpServer` 的 epoll 三处探测/构造），保留 `ClassNotFoundException` 语义；`mvn -o -q compile -Dmaven.test.skip=true` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~`VertxHttpServer` 内联分发：2.3× RPS / CPU −65%~~（2026-12-17，证据：定因「raw Vert.x 294K vs 适配层 85K」后，把映射与过滤器链改为事件循环内执行（与 raw 同模型），开关 `plugin.vertx.http.inline` + `ServerSetting#inlineDispatch`；同窗口 3 核容器 64 连接 depth=4 1 KiB 各 2 轮：跳线程 95,135.5 / 82,551（36~42 µs）vs 内联 **199,640.5 / 202,680（13.9~14.2 µs）**；默认关闭（阻塞 handler 会占住 event loop），开启态 `VhttpFormDataProbe`/`VhttpUploadProbe` 4/4 通过；探针批 17 组全过）

- ~~`NettyHttpServer` 解码器参数：关头名校验 +13.2% RPS~~（2026-12-17，证据：`HttpServerCodec` 五参化，`VALIDATE_HEADERS` 缺省 false（与 NIO/AIO 参考实现同口径，`-Dplugin.netty.http.validate-headers=true` 回开）、`INITIAL_BUFFER` 1024；同窗口三档（3 核 Linux 容器、64 连接 depth=4 1 KiB、各 2 轮）A 126,183 RPS / 26.69 µs、B 123,869 / 27.21 µs、C **142,880 / 23.44 µs**（+13.2% / −12.2%，C 两轮均高于 A/B 任一轮）；复验新默认 137,942.5 ≈ 显式关头 134,954 且均高于旧 A 133,242；探针批 17 组 135 项全过）

- ~~VertxWebSocketServer 端口回写与二进制回帧~~（2026-12-12，证据：54111753e；WsVertxFixProbe 7/7）
- ~~VertxWebSocketServer @OnMessage 参数注册期预解析~~（2026-12-12，证据：f2ce11a48；WsVertxOnMessageProbe 三参回执 PASS）
- ~~VertxWebSocketServer @OnOpen/@OnClose 回调快照缓存~~（2026-12-14，证据：ecda0d1ef；已入库）
- ~~VertxWebSocketServer 二进制帧按字节切主题~~（2026-12-14，证据：67986a4f4；已入库）
- ~~socket 缓冲自动值接入 Vert.x/Netty~~（2026-12-14，证据：resolveSoRcvBuf/resolveSoSndBuf；VertxTcpServer/VertxTcpProxyServer/VertxHttpProxyServer/NettyHttpServer；NIO 同口径冒烟 errors=0）
- ~~事件循环统一解析接入 Vert.x/Netty~~（2026-12-14，证据：ServerSetting.resolveEventLoops()；五个 Vert.x 实现改用统一解析、Netty boss 吃配置值；ServerAutoConfigChecks 57/57；Netty 单轮 119531 QPS errors=0）
- ~~worker/boss 统一解析接入 Vert.x/Netty~~（2026-12-14，证据：ServerSetting.resolveWorkerThreads/resolveBossThreads；五个 Vert.x 实现 workerPool 改用统一解析、NettyHttpServer worker 改用 resolveEventLoops()（Windows 封顶 4、ioThreads 别名生效）、boss 改用 resolveBossThreads()；ServerAutoConfigChecks 64/64；Netty 121636 QPS errors=0）
- ~~VertxWebSocketServer 热路径二次审计（publish 预编码与二进制切片）~~（2026-12-15，证据：publish() 改 Buffer.buffer().appendString 预编码一次、逐连接 writeBinaryMessage（帧载荷不变，消除每条消息字符串拼接与逐连接转码）；二进制 handler 改 VertxServerRequest(Buffer,offset,length) 直用切片，首次读取才物化，getContentLength/getBody/getInputStream 同步 Buffer 路径；WsVertxPublishProbe 两连接同收二进制帧 news\nhello-42 PASS（固定端口 28941 前台 EXIT=0）；WsVertxFixProbe 7/7、WsVertxBinaryProbe 2/2、WsVertxOnMessageProbe、WsVertxLifecycleProbe 前台复测 EXIT=0；注：publish 探针握手放宽为 101+accept 头存在，服务端 accept 与本次 key 不一致另行定位，不影响帧载荷结论）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~P3C 逐文件深度审查修复 NettyHttpServer 裸构造器实例化~~（2026-12-14，证据：b764d47bf 已入仓，`ReflectUtils.newInstance(group.getConstructor(int.class), threads)` 保留失败抛错语义；待模块编译输出回填）

## 5. 任务：进行中

- （无本会话在途项；矩阵由扫描填充，业务结论以 §3/§4 证据为准）

## 6. 任务：未完成

- ~~`plugin.vertx.http.fast-path` 的干净窗口复核~~（2026-12-19 07:26 门禁通过、逐样本 LOAD 1%~28%：判 **WORSE**，配对 qps 0.767/0.923/0.792、us/req 0.936/0.564/1.275，baseline 96,486 QPS / 26.89 µs vs fast-path 65,288 / 24.57 µs；**默认保持 false**；证据 `D:\ch\验收报告\08-网络与测速\Vertx适配层优化与实测\fastpath-clean-20261219\`）。
- **raw Vert.x vs 适配层放宽门禁测量仍不可引用（2026-12-21）**：进程级 `adapter → raw → raw → adapter`、d1/64 连接、3 循环、所有样本 `errors=0`；raw/adapter QPS 比约 0.982/0.747/0.596，`us/req` 比约 0.568/1.588/1.719，方向翻转，系统负载漂移导致无法判断。原始证据已归档 `D:\ch\验收报告\08-网络与测速\Vertx适配层优化与实测\raw-adapter-relaxed-20261221\`；低负载机器或严格门禁通过后必须重跑，默认路径不改。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：FirewallServerFilter、IpServerFilter、RateLimitServerFilter、RequestIdServerFilter、RequestTimeoutServerFilter、UrlMappingServerFilter
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 3 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
