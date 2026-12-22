模块：utils-support-deeplearning-safetensors-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-deeplearning-parent/utils-support-deeplearning-safetensors-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：本地 safetensors 模型运行时，提供模型注册、下载、翻译器与 Python 服务分发，以及 `ChatClient`/`EmbeddingClient` 等本地推理客户端实现。
- 依赖方向：上游为 `utils-support-common-starter` 的 AI 契约（`com.chua.common.support.ai.*`）与 deeplearning 抽象；下游为 AI 业务宿主（如 `spring-api-support-common-ai-starter` 等消费方经 SPI 取实现）。
- 边界：归属本模块的是 safetensors 模型目录、下载与 Runner 分发、输出净化（如 SVG）；不归属渠道业务、账号凭据或页面渲染。见规则.md R1/R2：模型能力通过契约与 SPI 暴露，宿主不得穿透到本模块的持久层。
- 装配入口：`ServiceProvider` SPI 索引 `META-INF/extensions/*` + `@Spi("safetensors")` 实现类；模型清单目录由 `SafeTensorModelRegistry` / `SafeTensorModelRegistrar` 提供。
- 协作契约（与相邻模块）：与前端 `ReSvgPreview` 通过净化后的 SVG 字符串契约协作；服务端净化器是第一道闸门，前端 sandbox 是第二道。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Mirage 端侧视觉（Python Runner + Java 注册/类型解析/结构化输出透传） | 支持 | `SafeTensorModelRegistry`（`mirage`/`vlm`）、`SafeTensorModelTranslator` vlm 结构透传分支、`python_service/safetensor_models.py` `MirageRunner`；`cactus-compute` 4.3.1 真推理：合成图 describe（scene/objects/text/relations/reasoning）+ 本仓 Runner describe/extract 两路均 PASS（`temp/svg-accept/mirage-probe-out.json`）；`/infer` 轻量路由/校验四判 PASS（非法类型与缺图均 500、健康仍通），整图 HTTP 复测 PASS（299.9s，`objects/text` 命中 `MIRAGE TEST 42`，`temp/svg-accept/mirage-infer-retest.txt`；此前 900 秒读超时为共享机重压）；中文合成图复验：默认语言对象正确但中文 OCR 读成 `TE`/`super`，`language=zh` 亦然（非中文支持），7 种欧洲语言见上游说明 |
| qwen_svg 文本输出接入骨架（注册、参数、Python Runner 分发） | 降级 | `SafeTensorModelRegistry`、`SafeTensorModelTranslator`、`python_service/safetensor_models.py`；2026-12-14 复查 HF：`Qwen/Qwen-SVG` 与 `Qwen/Qwen-SVG-8B` 均 404、组织搜索为空，官方权重仍未发布，端到端生成未测 |
| SVG 服务端净化（脚本/事件/外链整块删除，危险 URL 整属性删除） | 支持 | `SvgSanitizer.java`；`SvgSanitizerTest` 10/10（2026-12-14 复跑） |
| qwen-svg 模型清单与参数契约 | 支持 | `QwenSvgModelCatalogTest` 2/2（2026-12-14 复跑） |
| facade-vlm 门面（Pillow 统计摘要：尺寸/均值色/主导色） | 支持 | `LocalVisionUnderstandingRunner`；经 `_create_runner(facade-vlm,vlm)` 真调合成图 PASS（640x480、mean_rgb 三元）；纯统计路径，不冒充深度 VLM |
| 其余 VLM 真模型（MiniMind-3V 等 transformers 路径） | 未实测 | `VlmRunner`；本机无 modelscope 且未下载权重，未做真推理 |
| safetensors 模型注册与下载管理 | 未实测 | `SafeTensorModelRegistrar`、`download/SafeTensorModelDownloadManager.java`；本轮未做全量下载验收 |
| 多模态本地 Client 其余项（embedding/feature/audio/image/text-to-audio） | 未实测 | `@Spi("safetensors")` 实现类；本轮只验 qwen-svg 净化链路与 facade-vlm 门面 |

## 3. SPI 支持矩阵

| SPI 接口 | 状态 | 实现类 | 所在模块 | 别名 | 依据 |
| --- | --- | --- | --- | --- | --- |
| `com.chua.common.support.ai.chat.ChatClient` | 未实测 | `SafeTensorChatClient` | utils-support-deeplearning-safetensors-starter | `safetensors` | `@Spi("safetensors")` + `META-INF/extensions/com.chua.common.support.ai.chat.ChatClient` |
| `com.chua.common.support.ai.embedding.EmbeddingClient` | 未实测 | `SafeTensorEmbeddingClient` | utils-support-deeplearning-safetensors-starter | `safetensors` | `@Spi("safetensors")` + `META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient` |
| `com.chua.common.support.ai.feature.FeatureClient` | 未实测 | `SafeTensorFeatureClient` | utils-support-deeplearning-safetensors-starter | `safetensors` | `@Spi("safetensors")` + `META-INF/extensions/com.chua.common.support.ai.feature.FeatureClient` |
| `com.chua.common.support.ai.audio.AudioClient` | 未实测 | `SafeTensorAudioClient` | utils-support-deeplearning-safetensors-starter | `safetensors` | `@Spi("safetensors")` + `META-INF/extensions/com.chua.common.support.ai.audio.AudioClient`；另含 `VirtualClient` 索引 |
| `com.chua.common.support.ai.audio.TextToAudioClient` | 未实测 | `SafeTensorTextToAudioClient` | utils-support-deeplearning-safetensors-starter | `safetensors` | `@Spi("safetensors")` + `META-INF/extensions/com.chua.common.support.ai.audio.TextToAudioClient` |
| `com.chua.common.support.ai.image.ImageClient` | 未实测 | `SafeTensorImageClient` | utils-support-deeplearning-safetensors-starter | `safetensors` | `@Spi("safetensors")` + `META-INF/extensions/com.chua.common.support.ai.image.ImageClient` |
| `com.chua.deeplearning.support.engine.ModelRegistrar` | 未实测 | `SafeTensorModelRegistrar` | utils-support-deeplearning-safetensors-starter | - | `META-INF/extensions/com.chua.deeplearning.support.engine.ModelRegistrar` |

## 4. 任务：已完成

- ~~依赖收敛适配：显式声明 OpenCV（核心 starter 的 `org.openpnp:opencv` 已改 `provided` 不再传递）~~（2026-12-22，证据：`pom.xml` 新增 `org.openpnp:opencv`（版本由根 POM 管理），`SafeTensorImageUtils` 经 `ImageUtils.toMat/toBufferedImage` 编解码图像运行期必备；`mvn -o -q -pl utils-support-deeplearning-parent/utils-support-deeplearning-onnx-starter,utils-support-deeplearning-parent/utils-support-deeplearning-pytorch-starter,utils-support-deeplearning-parent/utils-support-deeplearning-safetensors-starter clean compile -DskipTests` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）
- ~~qwen_svg 接入骨架与 SVG 净化（注册/参数/Python Runner/前端净化同口径）~~（2026-12-13，证据：`SvgSanitizerTest` 10/10、`QwenSvgModelCatalogTest` 2、前端探针 17/17；验收报告 `01-AI控制台/Qwen-SVG生产级验收`）
- ~~危险 URL 改整属性删除（避免残留惰性脚本字符串）~~（2026-12-14，证据：`SvgSanitizerTest` 10/10 复跑、前端探针 17/17、隔离宿主 DOM `hasHref=false`）
- ~~Mirage 接入骨架（Python `MirageRunner` + Java 注册/类型解析/结构化输出透传）~~（2026-12-14，证据：`MirageModelCatalogTest` 2/2 + `QwenSvgModelCatalogTest` 2/2 + `SvgSanitizerTest` 10/10，合计 14/14；真推理 `temp/svg-accept/mirage-probe.py` 两路 PASS + 本仓 Runner describe/extract 两路 PASS）

## 5. 任务：进行中

- Qwen-SVG 真实生成验收（2026-12-14 开始）：阻塞为官方权重未发布；下一步为权重可用后真调 `/infer`、截断/超限路径与真浏览器 sandbox 复验。

## 6. 任务：未完成

- Mirage 中文不支持已实测（默认与 `language=zh` 均把中文读成 `TE`/`super`，上游仅 7 种欧洲语言；真实照片仍未测，不得标中文支持）
- Mirage 共享机时延偏高（合成图 describe 约 15s 起、Runner 路径约 500s、中文图双路约 522s/637s，含引擎预热与共享机争抢；前置：独占窗口复测时延再下结论）
- qwen_svg 端到端生成未测（原因：官方权重未发布，2026-12-14 复查 `Qwen/Qwen-SVG` 仍 404；前置：权重发布后真调 `/infer` 并截图归档）
- 其余多模态 safetensors Client 全量矩阵未扫描填充（原因：本轮只验 qwen-svg 净化链路与 facade-vlm 门面；前置：逐 Client 真实推理验收）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`SafeTensorModelRegistry`（注册表）、`SafeTensorModelTranslator`（参数与输出分支）、`SvgSanitizer`（服务端净化第一道闸门）、`python_service/safetensor_models.py`（Runner 分发）。
- 当前有效口径：净化必须整属性删除 `javascript:`/外链 `href/src`，不能只剥协议残留 `href="window..."`；前端仍走 sandbox iframe，两层同口径。
- 易踩坑：`ServiceProvider` 名称规范化为大写；SPI 索引缺失会让实现不可见；PowerShell 里 `-Dtest=A,B` 逗号会被拆参，必须整体加引号；聚合构建缺子模块 POM 时改用模块 POM 直跑单测。
- 最近一次大任务结论：qwen-svg 接入骨架已可发布，端到端生成仍未测（2026-12-14 复查官方权重仍 404），证据见验收报告 `01-AI控制台/Qwen-SVG生产级验收`；Mirage 已真推理通过（describe 两路 + Runner describe/extract 两路，合成图 OCR 命中 `MIRAGE TEST 42`、对象名 `red circle`/`blue square`），中文合成图已实测不支持（默认与 `zh` 均读成 `TE`/`super`），真实照片未测，时延在共享机偏高需独占窗口复测。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
