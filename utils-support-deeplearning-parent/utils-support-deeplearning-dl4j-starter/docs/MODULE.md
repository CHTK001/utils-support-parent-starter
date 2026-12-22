模块：utils-support-deeplearning-dl4j-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-dl4j-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：DL4J / Deeplearning4j 训练模块：基于 ImageNet 预训练模型的迁移学习训练能力（utils-support-deeplearning-dl4j-starter，utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-dl4j-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.deeplearning.support.dl4j | 支持 | 源码包 com.chua.deeplearning.support.dl4j（9 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.deeplearning.support.dl4j.infer | 支持 | 源码包 com.chua.deeplearning.support.dl4j.infer（3 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.deeplearning.support.dl4j.train | 支持 | 源码包 com.chua.deeplearning.support.dl4j.train（2 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-deeplearning-dl4j-starter | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~依赖复检：核心 starter 的 `opencv` 改 `provided` 后确认 `ResNet50InferenceModel` 的 `org.opencv.core.Mat` 来源~~（2026-12-22，证据：`mvn -o -q -pl utils-support-deeplearning-parent/utils-support-deeplearning-dl4j-starter clean compile -DskipTests` EXIT=0；依赖树无 `org.openpnp:opencv`，classpath 扫描确认 `org.bytedeco:opencv:4.14.0-1.5.14` 提供 `org/opencv/core/Mat.class`；`README.md` 已同步）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.deeplearning.support.dl4j、com.chua.deeplearning.support.dl4j.infer、com.chua.deeplearning.support.dl4j.train
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：`ResNet50InferenceModel` 的 `org.opencv.core.Mat` 由 DataVec/DL4J 传递的 `org.bytedeco:opencv` 提供；不要为本模块再声明 `org.openpnp:opencv`，否则会同时引入两份同包 `org.opencv` 实现
- 最近一次大任务结论：2026-12-22 复检核心依赖收敛影响（编译 EXIT=0、OpenCV 来源为 `org.bytedeco:opencv`，见 §4）；此前 2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
