模块：utils-support-deeplearning-pytorch-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-pytorch-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：PyTorch / DJL 推理引擎模块：图像分类、目标检测、特征提取等（utils-support-deeplearning-pytorch-starter，utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-pytorch-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：SPI 索引 META-INF/extensions 提供 5 个接口、5 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.ai.chat.ChatClient、com.chua.common.support.ai.embedding.EmbeddingClient、com.chua.common.support.ai.feature.FeatureClient、com.chua.common.support.ai.image.ImageClient、com.chua.deeplearning.support.engine.ModelRegistrar；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.ai.chat.ChatClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.embedding.EmbeddingClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.feature.FeatureClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.feature.FeatureClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.common.support.ai.image.ImageClient（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引（实现明细见 §3） |
| SPI 实现组 com.chua.deeplearning.support.engine.ModelRegistrar（1 个实现） | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引（实现明细见 §3） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.ai.chat.ChatClient | pytorch | com.chua.deeplearning.support.pytorch.PytorchChatClient | utils-support-deeplearning-pytorch-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.chat.ChatClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.embedding.EmbeddingClient | pytorch | com.chua.deeplearning.support.pytorch.PytorchEmbeddingClient | utils-support-deeplearning-pytorch-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.feature.FeatureClient | pytorch | com.chua.deeplearning.support.pytorch.PytorchFeatureClient | utils-support-deeplearning-pytorch-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.feature.FeatureClient 索引登记；本模块源码含实现类 |
| com.chua.common.support.ai.image.ImageClient | pytorch | com.chua.deeplearning.support.pytorch.PytorchImageClient | utils-support-deeplearning-pytorch-starter | 支持 | META-INF/extensions/com.chua.common.support.ai.image.ImageClient 索引登记；本模块源码含实现类 |
| com.chua.deeplearning.support.engine.ModelRegistrar | - | com.chua.deeplearning.support.pytorch.PytorchModelRegistrar | utils-support-deeplearning-pytorch-starter | 支持 | META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~依赖收敛适配：显式声明 OpenCV（核心 starter 的 `org.openpnp:opencv` 已改 `provided` 不再传递）~~（2026-12-22，证据：`pom.xml` 新增 `org.openpnp:opencv`（版本由根 POM 管理）；`mvn -o -q -pl utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter,utils-support-deeplearning-parent/utils-support-deeplearning-pytorch-starter,utils-support-deeplearning-parent/utils-support-deeplearning-safetensors-starter clean compile -DskipTests` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）
- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：PytorchChatClient、PytorchEmbeddingClient、PytorchFeatureClient、PytorchImageClient、PytorchModelRegistrar
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 2 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
