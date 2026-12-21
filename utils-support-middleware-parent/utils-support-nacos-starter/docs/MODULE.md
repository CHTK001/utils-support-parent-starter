模块：utils-support-nacos-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-nacos-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：Nacos 服务发现注册中心集成（utils-support-nacos-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-nacos-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 4 个接口、4 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.config.center.ConfigCenter、com.chua.common.support.network.discovery.ServiceDiscovery、com.chua.common.support.lang.datasource.kv.KvEngine（别名 nacos）、com.chua.datasource.support.middleware.MiddlewareClientProvider；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 指定 Nacos dataId/group 的 PolledDirectory 配置变更适配 | 支持（真实 Nacos 未实测） | `NacosPolledDirectory` 使用 `NacosConfigCenter.listenRaw`；只订阅已知 dataId，不提供全量配置枚举；`NacosPolledDirectoryPortalTest` 验 SPI 与必填 dataId |
| SPI 实现组 com.chua.common.support.config.center.ConfigCenter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.ServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |
| KV 存储 `KvEngine`（别名 `nacos`）：配置中心当 KV、前缀查询靠索引 dataId | 未实测 | 实现与 SPI 索引已落地；离线只验到「SPI 可取实例 + 不可达时的读写语义」（`NacosKvEngineTest` 4/4），真实 put/get/delete/前缀需部署 Nacos 后复验（本地无可离线嵌入的 Nacos 服务端） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.lang.directory.PolledDirectory | nacos | com.chua.nacos.support.directory.NacosPolledDirectory | utils-support-nacos-starter | 支持（真实 Nacos 通知未实测） | `META-INF/extensions/com.chua.common.support.lang.directory.PolledDirectory` + `@Spi("nacos")`；`NacosPolledDirectoryPortalTest` |
| com.chua.common.support.config.center.ConfigCenter | nacos | com.chua.nacos.support.config.NacosConfigCenter | utils-support-nacos-starter | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.ServiceDiscovery | nacos | com.chua.nacos.support.discovery.NacosServiceDiscovery | utils-support-nacos-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | nacos | com.chua.nacos.support.spi.NacosClientProvider | utils-support-nacos-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.kv.KvEngine | nacos | com.chua.nacos.support.kv.NacosKvEngine | utils-support-nacos-starter | 未实测 | META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine 索引登记；`NacosKvEngineTest` 4/4 只验 SPI 与不可达语义，真实读写待部署 Nacos 复验 |

## 4. 任务：已完成

- ~~补 Nacos 指定配置的 PolledDirectory 适配~~（2026-12-21，证据：`NacosPolledDirectory`、原始 dataId listener 注册/移除与 SPI 索引；门户测试覆盖索引与参数；真实服务端通知未实测）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~补齐 `KvEngine` 的 Nacos 实现（此前只有 file/jdbc/rocksdb/chronicle/redis/valkey）~~（2026-12-16，证据：`NacosKvEngine` + SPI 索引 `nacos=`；`NacosKvEngineTest` 4/4（SPI 取实例、不可达读返回 null、写抛可读异常、Properties 构造持有客户端），`mvn -o test -pl utils-support-middleware-parent/utils-support-nacos-starter` BUILD SUCCESS；**真实读写链路未实测**，计入 §6）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- `NacosKvEngine` 真实读写链路未实测（原因：本地仓没有可离线嵌入的 Nacos 服务端，nacos-client 走 gRPC，桩服务端成本不可接受；前置：部署 Nacos 后按 `NacosKvEngineTest` 的用例补 put/get/delete/incr/前缀索引断言，并把 §2/§3 状态改回「支持」）
- `NacosPolledDirectory` 真实配置发布/删除通知未实测（需可连接 Nacos 服务端；只对显式 dataId/group 订阅，当前 ConfigCenter 无全量 dataId 枚举）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：NacosClientProvider、NacosConfigCenter、NacosServiceDiscovery
- Nacos directory 适配口径（2026-12-21）：配置 dataId 是 Nacos 的配置对象；listener 通过 SDK 长轮询/gRPC 接收完整内容，新增/更新/删除映射 CREATE/MODIFY/DELETE。不能把它描述成行级 CDC，也不能声称 Nacos 支持配置全量目录枚举或 before/after 数据库镜像。
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 2026-12-16 新增 `KvEngine`（`@Spi("nacos")`，`com.chua.nacos.support.kv.NacosKvEngine`）：
  - **把配置中心当 KV**：key → dataId（`prefix + key`，默认前缀 `chua-kv:`），value → 配置内容，分组默认 `DEFAULT_GROUP`；天然带命名空间隔离与监听能力。
  - **前缀查询靠索引 dataId**（默认 `chua-kv-index`，换行分隔的 key 列表）：Nacos 客户端没有「列出前缀下全部 dataId」的公开 API，`put/delete` 时同步维护索引，`findAllByPrefix` 先读索引再逐条取值。代价已写进类注释：索引非事务、绕过本引擎直写不登记、key 数量受单条配置内容上限约束；要强一致全量列举请换 Redis/文件实现。
  - **原子性**：`incr` 是读-改-写，**非原子**（Nacos 无 CAS），并发自增可能丢计数；原子计数用 Redis/ZooKeeper 实现。
  - **故障语义（实测）**：服务端不可达且无本地快照时，读路径返回 `null`（与「key 不存在」不可区分，**不能用 `get()==null` 判健康**）；写路径 `publishConfig` 返回 false → 本层抛 `IllegalStateException("Nacos KV 写入失败…")`，客户端抛 `NacosException` 时转 `NacosClientException`。
  - **测试口径**：4 个用例各起一个客户端，单次约 7s（连不上会按 timeout 重试），整类约 31s；`mvn -o test -pl utils-support-middleware-parent/utils-support-nacos-starter "-Dmaven.test.skip=false" "-DskipTests=false"`。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
