模块：utils-support-minio-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-minio-starter｜构建：pom.xml｜最后更新：2026-12-21

## 1. 模块说明

- 一句话定位：MinIO 对象存储集成模块，支持本地测试和 S3 兼容存储（utils-support-minio-starter，utils-support-parent-starter/utils-support-filesystem-parent/utils-support-minio-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、1 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.storage.FileStorage；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.storage.FileStorage（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.storage.FileStorage 索引（实现明细见 §3） |
| 对象变化监听（FileStorage 快照轮询） | 支持（真实 MinIO 未实测；漏掉两次轮询间短命对象） | `MinioObjectChangeSource` 复用 common 快照差异实现；真实通知端点未测 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.storage.FileStorage | minio | com.chua.minio.support.storage.MinioFileStorage | utils-support-minio-starter | 支持 | META-INF/extensions/com.chua.common.support.storage.FileStorage 索引登记；本模块源码含实现类 |
| com.chua.common.support.storage.change.ObjectChangeSource | minio | com.chua.minio.support.storage.MinioObjectChangeSource | utils-support-minio-starter | 支持（轮询；MinIO 真实服务未实测） | `META-INF/extensions/com.chua.common.support.storage.change.ObjectChangeSource`；继承 common 快照轮询器，构造时创建并拥有 MinioFileStorage |

## 4. 任务：已完成

- ~~接入 MinIO ObjectChangeSource~~（2026-12-21，证据：`MinioObjectChangeSource` + SPI 索引；`MinioObjectChangeSourcePortalTest` 1/1；真实 MinIO 服务未实测）

- ~~按能力族归位父模块：middleware → filesystem（对象存储归 FileStorage 族）~~（2026-12-17，证据：`mvn -o compile` EXIT=0、父 POM validate EXIT=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：MinioFileStorage
- 对象变更是通用 FileStorage 分页快照差异，不是 MinIO 原生通知；轮询区间内短命对象不可见，失败扫描不产生删除事件。
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
