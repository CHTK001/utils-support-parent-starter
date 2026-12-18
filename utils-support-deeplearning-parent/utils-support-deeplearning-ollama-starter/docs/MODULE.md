模块：utils-support-deeplearning-ollama-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-ollama-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Ollama 本地大模型推理服务集成：通过 OpenAI 兼容端点与原生 /api/tags 提供本地 LLM 对话、模型列表（SPI provider="ollama"）（utils-support-deeplearning-ollama-starter，utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-ollama-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.ollama.support | 支持 | 源码包 com.chua.ollama.support（8 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| VirtualClient | ollama | com.chua.ollama.support.OllamaAudioClient | utils-support-deeplearning-ollama-starter | 支持（已注册，同包扫描） | `@Spi("ollama")`；无索引，靠同包扫描 |
| ChatClient | ollama | com.chua.ollama.support.OllamaChatClient | utils-support-deeplearning-ollama-starter | 支持（已注册，同包扫描） | 同上 |
| EmbeddingClient | ollama | com.chua.ollama.support.OllamaEmbeddingClient | utils-support-deeplearning-ollama-starter | 支持（已注册，同包扫描） | 同上 |
| FeatureClient | ollama | com.chua.ollama.support.OllamaFeatureClient | utils-support-deeplearning-ollama-starter | 支持（已注册，同包扫描） | 同上 |
| ImageClient | ollama | com.chua.ollama.support.OllamaImageClient | utils-support-deeplearning-ollama-starter | 支持（已注册，同包扫描） | 同上 |
| （未声明实现接口） | ollama-manager | com.chua.ollama.support.OllamaManager | utils-support-deeplearning-ollama-starter | 未实测 | 类上有 `@Spi("ollama-manager")` 但未 implements 任何接口，属服务定位器而非 SPI 实现，待核实 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.ollama.support
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：待人工补充：本次为 2026-12-14 自动源码扫描填充（索引/@Spi/端点/依赖/入口），边界判断与坑位需模块 owner 复核
- 最近一次大任务结论：2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
