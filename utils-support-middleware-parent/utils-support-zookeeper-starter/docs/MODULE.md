模块：utils-support-zookeeper-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-zookeeper-starter｜构建：pom.xml｜最后更新：2026-12-16

## 1. 模块说明

- 一句话定位：ZooKeeper 服务发现注册中心集成（utils-support-zookeeper-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-zookeeper-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 6 个接口、6 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.config.center.ConfigCenter、com.chua.common.support.network.discovery.AbstractServiceDiscovery、com.chua.common.support.network.discovery.ServiceDiscovery、com.chua.common.support.lang.datasource.kv.KvEngine（别名 zookeeper）、com.chua.datasource.support.middleware.MiddlewareClientProvider、com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.config.center.ConfigCenter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.AbstractServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.ServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider 索引（实现明细见 §3） |
| KV 存储 `KvEngine`（别名 `zookeeper`）：znode 按 key 平铺、前缀查询、原子自增 | 支持 | `ZookeeperKvEngineTest` 7/7：真实内嵌 ZooKeeper 服务端跑 get/put/contains/delete/覆盖写/null 删除/并发 4×25 自增不丢计数/前缀过滤与 `/` 编码回读/缺根返回空/SPI 实例可用 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.config.center.ConfigCenter | zookeeper | com.chua.zookeeper.support.config.ZookeeperConfigCenter | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.AbstractServiceDiscovery | zookeeper | com.chua.zookeeper.support.discovery.ZookeeperServiceDiscovery | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.ServiceDiscovery | zookeeper | com.chua.zookeeper.support.discovery.ZookeeperServiceDiscovery | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | zookeeper | com.chua.zookeeper.support.spi.ZookeeperClientProvider | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider | zookeeper | com.chua.zookeeper.support.manage.ZookeeperManageProviderImpl | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider 索引登记；本模块源码含实现类 |
| com.chua.common.support.lang.datasource.kv.KvEngine | zookeeper | com.chua.zookeeper.support.kv.ZookeeperKvEngine | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.lang.datasource.kv.KvEngine 索引登记；`ZookeeperKvEngineTest` 7/7 真实链路 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~补齐 `KvEngine` 的 ZooKeeper 实现（替代此前只有 file/jdbc/rocksdb/chronicle/redis/valkey 的缺口）~~（2026-12-16，证据：`ZookeeperKvEngine` + SPI 索引 `zookeeper=`；门户测试 `ZookeeperKvEngineTest` 7/7（真实内嵌 ZK 服务端），`mvn -o test -pl utils-support-middleware-parent/utils-support-zookeeper-starter` BUILD SUCCESS，11 项含既有 4 项）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ZookeeperClientProvider、ZookeeperConfigCenter、ZookeeperManageProviderImpl、ZookeeperServiceDiscovery
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 2026-12-16 新增 `KvEngine`（`@Spi("zookeeper")`，`com.chua.zookeeper.support.kv.ZookeeperKvEngine`）：
  - **布局**：所有 key 平铺在 `root`（默认 `/chua/kv`）下，znode 名 = URL 编码后的 key，因此 key 里的 `/`、空格、中文都不会变成层级；`findAllByPrefix` 只列 `root` 的直接子节点再按解码后的 key 过滤，不做全树遍历。
  - **原子自增**：`incr` 用 `getData(storingStatIn).withVersion(...)` 的 CAS 重试（最多 32 次），4 线程 × 25 次实测不丢计数；`put` 则是「先查存在再 create/setData」，并发 create 撞车退化为覆盖写。
  - **能力边界**：TTL 不支持（ZK 无过期语义，沿用接口默认的 `UnsupportedOperationException`）；支持 `Properties` 构造与复用外部 `ZookeeperClient` 的构造（复用时不 close）。
  - **测试要的 test 作用域依赖**：ZK 3.9 内嵌服务端会拉 `com.codahale.metrics.Reservoir`（`io.dropwizard.metrics:metrics-core`）与 `org.xerial.snappy.SnappyInputStream`（`org.xerial.snappy:snappy-java`），两者只在服务端路径触发，故声明为 test 作用域，生产客户端不需要。
  - **跑法**：`mvn -o test -pl utils-support-middleware-parent/utils-support-zookeeper-starter "-Dmaven.test.skip=false" "-DskipTests=false"`（根 POM 默认两个 skip 开关都开）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
