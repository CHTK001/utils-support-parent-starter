模块：utils-support-network-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-network-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 待扫描填充 | 未实测 | 待扫端点/入口后填真实功能行 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 待扫描填充 | - | - | utils-support-network-starter | 未实测 | 待扫 `META-INF/extensions` 索引与 `@Spi` 后填 |

## 4. 任务：已完成

- ~~VertxWebSocketServer 端口回写与二进制回帧~~（2026-12-12，证据：54111753e；WsVertxFixProbe 7/7）
- ~~VertxWebSocketServer @OnMessage 参数注册期预解析~~（2026-12-12，证据：f2ce11a48；WsVertxOnMessageProbe 三参回执 PASS）
- ~~VertxWebSocketServer @OnOpen/@OnClose 回调快照缓存~~（2026-12-14，证据：ecda0d1ef；已入库）
- ~~VertxWebSocketServer 二进制帧按字节切主题~~（2026-12-14，证据：67986a4f4；已入库）
- ~~socket 缓冲自动值接入 Vert.x/Netty~~（2026-12-14，证据：resolveSoRcvBuf/resolveSoSndBuf；VertxTcpServer/VertxTcpProxyServer/VertxHttpProxyServer/NettyHttpServer；NIO 同口径冒烟 errors=0）
- ~~事件循环统一解析接入 Vert.x/Netty~~（2026-12-14，证据：ServerSetting.resolveEventLoops()；五个 Vert.x 实现改用统一解析、Netty boss 吃配置值；ServerAutoConfigChecks 57/57；Netty 单轮 119531 QPS errors=0）
- ~~worker/boss 统一解析接入 Vert.x/Netty~~（2026-12-14，证据：ServerSetting.resolveWorkerThreads/resolveBossThreads；五个 Vert.x 实现 workerPool 改用统一解析、NettyHttpServer worker 改用 resolveEventLoops()（Windows 封顶 4、ioThreads 别名生效）、boss 改用 resolveBossThreads()；ServerAutoConfigChecks 64/64；Netty 121636 QPS errors=0）

## 5. 任务：进行中

- VertxWebSocketServer 热路径二次审计（2026-12-14 开始；端口回写/二进制回帧/@OnMessage 预解析/@OnOpen 缓存/二进制切主题已完成；本轮细化：publish 预编码 Buffer 一次扇出、二进制 handler 直用 Buffer 切片免整帧 getBytes）

## 6. 任务：未完成

- 功能矩阵与 SPI 矩阵待扫描填充（原因：模块文档新建；前置：扫端点/入口与 SPI 索引后逐行填依据）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：
- 当前有效口径：
- 易踩坑：
- 最近一次大任务结论：
