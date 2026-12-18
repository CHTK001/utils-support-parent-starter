模块：utils-support-deeplearning-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：深度学习模块：ONNX / sherpa-onnx / PyTorch / Paddle / TensorFlow / AgentScope / LangChain4j / Llama.cpp / jitLLM（utils-support-deeplearning-parent，utils-support-parent-starter/utils-support-deeplearning-parent）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 聚合子模块 utils-support-deeplearning-onnx-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-onnx-starter |
| 聚合子模块 utils-support-deeplearning-sherpa-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-sherpa-starter |
| 聚合子模块 utils-support-deeplearning-pytorch-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-pytorch-starter |
| 聚合子模块 utils-support-deeplearning-paddle-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-paddle-starter |
| 聚合子模块 utils-support-deeplearning-tensorflow-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-tensorflow-starter |
| 聚合子模块 utils-support-deeplearning-mxnet-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-mxnet-starter |
| 聚合子模块 utils-support-deeplearning-agentscope-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-agentscope-starter |
| 聚合子模块 utils-support-deeplearning-langchain4j-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-langchain4j-starter |
| 聚合子模块 utils-support-deeplearning-opencv-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-opencv-starter |
| 聚合子模块 utils-support-deeplearning-safetensors-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-safetensors-starter |
| 聚合子模块 utils-support-deeplearning-3d-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-3d-starter |
| 聚合子模块 utils-support-deeplearning-ollama-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-ollama-starter |
| 聚合子模块 utils-support-deeplearning-laya-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-laya-starter |
| 聚合子模块 utils-support-deeplearning-dl4j-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-dl4j-starter |
| 聚合子模块 utils-support-deeplearning-weka-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-weka-starter |
| 聚合子模块 utils-support-deeplearning-jitllm-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-jitllm-starter |
| 聚合子模块 utils-support-deeplearning-wevisone-starter | 支持 | 构建清单 modules/workspaces：utils-support-deeplearning-wevisone-starter |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 无 | - | - | utils-support-deeplearning-parent | 不支持 | 扫描依据：META-INF/extensions 索引 0 条、@Spi 命中 0 处（无 @Spi 登记）、ServiceProvider.of 命中 0 处；本模块无 SPI 提供与消费 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：未识别到显式入口类（见 §2 扫描范围）
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 0 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
