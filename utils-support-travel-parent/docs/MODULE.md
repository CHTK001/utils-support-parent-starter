模块：utils-support-travel-parent｜仓库：utils-support-parent-starter｜路径：utils-support-travel-parent｜构建：pom.xml｜最后更新：2026-12-17

## 1. 模块说明

时间回溯能力族的聚合父模块，只做 `<modules>` 登记与统一父坐标，不含实现。

- **依赖方向**：子模块 → `utils-support-common-starter`；父模块不引入任何依赖。
- **边界**：能力族归本父模块；跨族共享契约仍在 common（`Engine`/`CleanFlow`/`CdcEngine`）。
- **装配入口**：无（`packaging=pom`）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 子模块聚合 | 支持 | `pom.xml` `<modules>`：`utils-support-travel-starter`（Redis 存储随 `utils-support-redis-starter` 发布） |
| 父坐标与版本单源 | 支持 | 根 POM `dependencyManagement` 已登记 `utils-support-travel-starter` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 本模块无 SPI 提供与消费 | — | — | utils-support-travel-parent | 支持（无 SPI） | 聚合父模块，无源码；`META-INF/extensions` 与 `@Spi` 零命中，SPI 分别见各子模块 `docs/MODULE.md` |

## 4. 任务：已完成

- ~~建立时间回溯父模块~~（2026-12-17，证据：`mvn -o -q compile -pl utils-support-travel-parent/utils-support-travel-starter -am` EXIT=0）

## 5. 任务：进行中

- 无（三个子模块均已落地；真实 Redis/数据库链路验收归子模块 §6）。

## 6. 任务：未完成

- 新增子模块时同步根 README 模块数与分组索引。

## 7. 上下文说明（大任务后必更新）

- 捕获（`cdc`/`jdbc-diff`）与 file/jdbc/memory 存储内聚在唯一子模块；Redis 存储实现按「实现跟依赖走」放在 `utils-support-redis-starter`（该模块已依赖 datalake-sink，新增 travel 依赖无额外负担）。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
