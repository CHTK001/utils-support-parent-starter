模块：utils-support-zookeeper-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-middleware-parent/utils-support-zookeeper-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：ZooKeeper 服务发现注册中心集成（utils-support-zookeeper-starter，utils-support-parent-starter/utils-support-middleware-parent/utils-support-zookeeper-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.config.center.ConfigCenter、com.chua.common.support.network.discovery.AbstractServiceDiscovery、com.chua.common.support.network.discovery.ServiceDiscovery、com.chua.datasource.support.middleware.MiddlewareClientProvider、com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.config.center.ConfigCenter（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.AbstractServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.network.discovery.ServiceDiscovery（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.MiddlewareClientProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引（实现明细见 §3） |
| SPI 实现组 com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider（1 个实现） | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.config.center.ConfigCenter | zookeeper | com.chua.zookeeper.support.config.ZookeeperConfigCenter | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.config.center.ConfigCenter 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.AbstractServiceDiscovery | zookeeper | com.chua.zookeeper.support.discovery.ZookeeperServiceDiscovery | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.AbstractServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.common.support.network.discovery.ServiceDiscovery | zookeeper | com.chua.zookeeper.support.discovery.ZookeeperServiceDiscovery | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.common.support.network.discovery.ServiceDiscovery 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.MiddlewareClientProvider | zookeeper | com.chua.zookeeper.support.spi.ZookeeperClientProvider | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.MiddlewareClientProvider 索引登记；本模块源码含实现类 |
| com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider | zookeeper | com.chua.zookeeper.support.manage.ZookeeperManageProviderImpl | utils-support-zookeeper-starter | 支持 | META-INF/extensions/com.chua.datasource.support.middleware.zookeeper.ZookeeperManageProvider 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：ZookeeperClientProvider、ZookeeperConfigCenter、ZookeeperManageProviderImpl、ZookeeperServiceDiscovery
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
