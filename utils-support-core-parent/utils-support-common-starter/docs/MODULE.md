模块：utils-support-common-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-common-starter｜构建：pom.xml｜最后更新：2026-12-14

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
| 待扫描填充 | - | - | utils-support-common-starter | 未实测 | 待扫 `META-INF/extensions` 索引与 `@Spi` 后填 |

## 4. 任务：已完成

- ~~Server 自动配置按传输家族细化（socket 缓冲统一解析）~~（2026-12-14，证据：ServerSetting.resolveSoRcvBuf/resolveSoSndBuf；VertxTcpServer/VertxTcpProxyServer/VertxHttpProxyServer/NettyHttpServer 接入；ServerAutoConfigChecks 57/57；NIO 同口径冒烟 132764/149753 QPS errors=0）
- ~~Server QoS 派生指标~~（2026-12-14，证据：ServerMetrics.getAverageQps/getErrorRate/getSuccessRate/getConnectionRejectRate/getLatencyQuantileMillis；/metrics 新增 server_requests_average_qps 等 gauge；ServerAutoConfigChecks 派生率断言 PASS）

## 5. 任务：进行中

- Server 自动配置按传输家族细化（2026-12-14 开始；已完成 socket 缓冲统一解析，下一步：核对 Vert.x eventLoops 与 Netty worker 的家族差异及显式覆盖）

## 6. 任务：未完成

- 功能矩阵与 SPI 矩阵待扫描填充（原因：模块文档新建；前置：扫端点/入口与 SPI 索引后逐行填依据）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：
- 当前有效口径：
- 易踩坑：
- 最近一次大任务结论：
