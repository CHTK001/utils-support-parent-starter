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

- ~~Server 自动配置按传输家族细化（事件循环统一解析）~~（2026-12-14，证据：ServerSetting.resolveEventLoops() 无参入口；VertxTcpServer/VertxTcpProxyServer/VertxHttpProxyServer/VertxHttpServer/VertxWebSocketServer 改用统一解析；NettyHttpServer boss 吃配置值；ServerAutoConfigChecks 57/57；NIO 86669/111191、Netty 119531 QPS 均 errors=0）
- ~~Server 自动配置按传输家族细化（worker/boss 统一解析）~~（2026-12-14，证据：ServerSetting.resolveWorkerThreads/resolveBossThreads；五个 Vert.x 实现 worker 改用统一解析（显式值不再被 cpus*4 静默抬高）、NettyHttpServer worker 改用 resolveEventLoops()、boss 改用 resolveBossThreads()；ServerAutoConfigChecks 64/64；Netty 121636 QPS errors=0）
- ~~Server QoS 派生指标~~（2026-12-14，证据：ServerMetrics.getAverageQps/getErrorRate/getSuccessRate/getConnectionRejectRate/getLatencyQuantileMillis；/metrics 新增 server_requests_average_qps 等 gauge；ServerAutoConfigChecks 派生率断言 PASS）
- ~~ServiceProvider/ObjectContext 存储与初始化优化（主体批次）~~（2026-12-14，证据：utils-support-common-starter mvn -o compile EXIT=0；对象门户测试 21/21 PASS；BOM=0/NOT_UTF8=0/U+FFFD=0；MODULE.md Verify pass=1）

## 5. 任务：进行中

- ServiceProvider/ObjectContext 生产级验收（2026-12-14 开始；下一步：回环探针覆盖惰性初始化、注册查询、保活、弱键、排序快照、类型缓存与判重，证据落 07-平台能力业务目录）
- codec 二级接口与公私钥算法（2026-12-14 开始；下一步：新接口落盘→三仓引用切换→编译与门户测试）

## 6. 任务：未完成

- 功能矩阵与 SPI 矩阵待扫描填充（原因：模块文档新建；前置：扫端点/入口与 SPI 索引后逐行填依据）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`ServiceProvider.of`、`DefaultServiceProvider`、`ServiceDefinitionFinder`、`ObjectContext`、`DefaultObjectContext`、`BeanDefinitionRegistry`、`AbstractBeanDefinition`。
- 当前有效口径：SPI 非动态发现惰性到首次查询；动态解析仍实时；保活表惰性且到期不 close；`ObjectContext` 静态表弱键；注册器排序快照缓存；类型层次/注解名按类共享；判重 peek 不触发初始化。
- 易踩坑：`ensureInitialized` 必须覆盖查询与注册入口；`clear()` 不清 registers 故排序快照不变，`close()` 必须清快照并复位 initialized；静态类级缓存需接受类加载器回收口径。
- 最近一次大任务结论：2026-12-14 主体优化已编译与门户测试通过；功能矩阵与 SPI 矩阵仍待扫描填充，不得据此标支持。
