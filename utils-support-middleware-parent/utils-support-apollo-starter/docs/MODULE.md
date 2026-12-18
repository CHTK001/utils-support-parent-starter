模块：utils-support-apollo-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-apollo-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：Apollo 配置中心服务发现集成（utils-support-apollo-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-apollo-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.config.center.ConfigCenter、com.chua.common.support.network.discovery.AbstractServiceDiscovery、com.chua.common.support.network.discovery.ServiceDiscovery、com.chua.common.support.lang.datasource.kv.KvEngine（别名 apollo，**只读**）、com.chua.datasource.support.middleware.MiddlewareClientProvider；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.config.center.ConfigCenter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.AbstractServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.ServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |
| KV 存储 `KvEngine`（别名 `apollo`）：**只读**，读配置中心当 KV、前缀查询直接过滤 namespace 属性 | 降级 | 读路径实现（`get/containsKey/findAllByPrefix`）；写入三条（`put/delete/incr`）恒抛 `UnsupportedOperationException` 并指向 Apollo OpenAPI。`ApolloKvEngineTest` 3/3：SPI 可取实例、写路径不静默、缺 appId 早失败；真实读链路待部署 Apollo（本地无内嵌配置服务） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.config.center.ConfigCenter | apollo | com.chua.apollo.support.config.ApolloConfigCenter | utils-support-apollo-starter | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.AbstractServiceDiscovery | apollo | com.chua.apollo.support.discovery.ApolloServiceDiscovery | utils-support-apollo-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.ServiceDiscovery | apollo | com.chua.apollo.support.discovery.ApolloServiceDiscovery | utils-support-apollo-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | apollo | com.chua.apollo.support.spi.ApolloClientProvider | utils-support-apollo-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.kv.KvEngine | apollo | com.chua.apollo.support.kv.ApolloKvEngine | utils-support-apollo-starter | 降级 | META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine 索引登记；**只读**（apollo-client 无写 API），写路径抛 `UnsupportedOperationException` 指向 OpenAPI；`ApolloKvEngineTest` 3/3 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~补齐 `KvEngine` 的 Apollo 实现（只读形态）~~（2026-12-16，证据：`ApolloKvEngine` + SPI 索引 `apollo=`；`ApolloKvEngineTest` 3/3（SPI 取实例、写路径抛 UnsupportedOperationException 且文案指向 OpenAPI、缺 appId 早失败），`mvn -o test -f utils-support-middleware-parent/utils-support-apollo-starter/pom.xml -Dmaven.test.skip=false -DskipTests=false` BUILD SUCCESS；**读链路未实测**，计入 §6）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- `ApolloKvEngine` 读链路未实测（原因：本地没有可离线嵌入的 Apollo config service；apollo-client 需要 meta/appId 才能取配置；前置：部署 Apollo 后补 `get/containsKey/findAllByPrefix` 的真实断言）
- Apollo **写**能力（`put/delete/incr`）未实现（原因：apollo-client 无写 API，必须走 OpenAPI「建/改 items + releases 发布」两步，且需要 env/cluster/namespace 与管理员 token；前置：用户确认是否授权本模块持有 OpenAPI 凭据与发布动作，默认不假设）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ApolloClientProvider、ApolloConfigCenter、ApolloServiceDiscovery
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 2026-12-16 新增 `KvEngine`（`@Spi("apollo")`，`com.chua.apollo.support.kv.ApolloKvEngine`）——**只读**：
  - **读**：一个 namespace（默认 `application`）的每条配置就是一个 KV；`get/containsKey` 走 `ConfigOperation`，`findAllByPrefix` 直接过滤 `getPropertiesMap()`，**不需要索引**（这是 Apollo 比 Nacos 好的地方：客户端能列出当前 namespace 的属性名）。
  - **写为什么不做**：`apollo-client` 只有读与监听；写入必须走 OpenAPI（`POST /openapi/v1/envs/{env}/apps/{appId}/clusters/{cluster}/namespaces/{ns}/items` 建/改，再 `POST .../releases` 发布），需要 env/cluster/token 且两步，缺一步等于没生效。本模块不替调用方假设这些参数，`put/delete/incr` 恒抛 `UnsupportedOperationException` 并在文案里给出该路径。
  - **构造口径**：SPI 走 `Properties`（`appId`/`meta`/`namespace`），另有无参构造（`kv.apollo.appId` 等系统属性）与「复用外部 `ApolloClient`」构造（复用时不 close）。`appId` 缺失直接 `IllegalArgumentException`，不留到运行期。
  - **`start()` 的副作用**：`ApolloClient.start()` 会写系统属性 `app.id`/`apollo.meta` 并预热 namespace，属既有实现行为；离线（meta 不可达）时会回落本地缓存/默认值，**不要把「读不到」判成服务端故障**。
  - **跑法**：`mvn -o test -f utils-support-middleware-parent/utils-support-apollo-starter/pom.xml "-Dmaven.test.skip=false" "-DskipTests=false"`（工作区根 reactor 若被他会话改坏，用 `-f` 单模块跑，避免整树 POM 校验失败）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
