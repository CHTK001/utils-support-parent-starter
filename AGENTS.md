# AGENTS.md — utils-support-parent-starter

> **模块边界与依赖铁律：[`../规则.md`](../规则.md)（`D:\ch\project\规则.md`），动手前必须先读并遵守。违反 R1/R2 = S0 严重 bug。**
> 全局规则：`C:\Users\Administrator\.config\opencode\AGENTS.md`；源码编辑红线：`C:\Users\Administrator\.agents\GLOBAL-SOURCE-EDITING-RULES.md`。

## 本仓库定位

**最底层工具库**。依赖方向：`spring-support-api-*` → `spring-support-parent` → `utils-*`。本仓库**不依赖任何上层业务 starter**。

**reactor 边界（2026-12-02 定版，真实踩坑）**：本根 POM 只登记 **12 个分组父模块**（core / filesystem / datatask / datasource / network / webrtc / deeplearning / cloud / datalake / middleware / extra / runtime）。`utils-support-native-parent`、`utils-support-models-parent`、`utils-support-resource-parent` 是工作区根 `D:\ch\project\` 下的**独立 git 仓库**（各自有 `.git` 与自己的 version），**不得**登记进本根 `<module>`，也**不得**在本仓库内建同 GAV 的 pom 副本（那是 `规则.md` R4 的「同一能力两份实现」= S0）。本仓库对 native 制品只做**文本引用**（README 说明 + 可选 SPI 依赖），运行期从独立仓库发布。


## 三条铁律（摘要，全文以 `规则.md` 为准）

1. **R1 禁止业务穿插**：本仓库不得出现任何业务 starter 的业务规则；上层也不得在自家重写本层已有的能力。
2. **R2 禁止穿透持久层**：跨模块取数只走契约；共享契约优先落在本层（`support/` 下的 SPI / 契约接口）。
3. **R4 缺能力就下沉**：上层缺少通用能力时，扩到本层，而不是在上层再造一份。**同一能力两份实现 = S0**（SPI 会命中错实现）。

## 本层职责

通用工具（HTTP、JSON、缓存、SPI、脚本/迁移、渠道上游契约如 `MagpieSupport` / `ChannelUpstreamProvider` / `ChannelHttp` 等）。新增能力先查本层是否已有同类实现。

## 数据库/表备份 SPI（2026-12-02 用户定版）

- 基础文件/目录备份 SPI 由 `BackupStrategy` 改名 **`BackupProvider`**（`EnhanceBackupStrategyProvider` → `EnhanceBackupProvider`），文件名与 SPI index 同步；不是新能力，不保留旧别名。
- 数据库/表备份分别走 **`DatabaseBackupProvider`** / **`TableBackupProvider`**；`DatabaseBackupDispatcher` 按 JDBC URL 选原生实现，工具缺失或原生执行失败时自动回落 `JdbcDatabaseBackupProvider`（结果标 `mode=jdbc` + `fallback=true` + 原因）。恢复不做自动兜底。
- 原生实现：MySQL `mysqldump`、PostgreSQL `pg_dump`（数据库级/表级）；SQL Server `sqlcmd BACKUP DATABASE`（仅同机、产物 `.bak`，表级走 JDBC）；H2 `SCRIPT TO`、SQLite `VACUUM INTO`（数据库级文件快照，表级走 JDBC）。Oracle `expdp` 写在数据库服务器，当前只走 JDBC，不得在能力矩阵里标原生。
- 原生命令执行用 `NativeCommandRunner`：stdout 直接落盘（不收集内存）、stderr 只留尾部诊断、超时终止进程树；密码走 `MYSQL_PWD` / `PGPASSWORD` 环境变量，不拼进命令行。
- 工具目录由 `plugin.monitor.database-backup.tool-dirs.<product>` 配置，未配置走 PATH；`.sqlite` 与 `.sql` 同为数据库备份产物，归档/清理/校验必须同时识别。

## Agent 核心与业务持久化边界（2026-12-01 用户明确）

- **Agent 核心不负责业务持久化**：只提供执行、配置、事件、存储契约与进程内默认状态；配置、会话、审批、挂起状态、运行记录、评测与长期记忆的持久化由 `pages/ai` 对应业务后端装配。
- Agent 默认记忆与压缩基线不得隐式选择文件或数据库存储；宿主显式注入 `MemoryStore` 后才使用该存储。通用文件/Engine 存储适配器可供宿主显式使用，不得作为 Agent 的隐式持久化策略。
- JDBC Agent 评测与挂起状态实现归 AI 业务后端，utils 只保留对应契约和内存实现，不保留引用上层包名的兼容实现。
- CLI 适配器默认仅保存进程内会话映射，外部 CLI 必需文件使用受控临时目录；业务后端通过 `AgentRuntimeStateProvider` 决定长期目录、原生会话映射及保留策略。下方历史 `~/.chua/agent-cli` 默认落盘口径已由本条取代。CLI 原生文件不是平台会话数据库的替代品。

## 渠道口径

渠道管理业务属于 `spring-support-account-starter`；本层只提供**契约与工具**，不持有渠道表、不实现渠道规则。

**支付不在本层（2026-12-02 定版）**：通用支付渠道 SPI（`com.chua.payment.spi.PaymentChannel` 与 alipay / tenpay 实现）以及原 `utils-support-payment-starter`、`utils-support-tencent-starter` 已整块并入 `spring-api-support-common-payment-starter`；支付宝 SDK 由该模块经 `spring-support-aliyun-starter` 取得，WxJava 由该模块直接声明。本层不得再新增支付契约、支付实现或支付 SDK 依赖。

## 模型资产归属（2026-12-02 用户定版）

- 模型文件（`.onnx`、`.pt`、`.pth`、`.pdmodel`、`.pb`、`.safetensors`、`.gguf`、`.ckpt`、`.onnx_data`、`*.extra_file` 等权重/外置权重）只允许放在 `utils-support-models-parent` 对应资源 jar；本仓库其它模块（starter、acceptance、测试资源）不得携带。
- 模型注册条目的 `downloadFiles` 必须列出主文件之外的词表、配置、标签与外置权重；同远程目录用相对文件名（按主文件目录拼接），跨目录用绝对 URL。
- 新增模型时先看 model-parent 资源目录的全部文件，再登记 `downloadFiles`；附属文件下载失败只告警、不阻断主文件，但文档不得声称“下载即完整可用”。
- 提交前运行 `node test/model-assets/check-model-assets.cjs`，输出 `violations=0`（任一命中即不得提交）。

## README 文档口径

- **示例先走 SPI / 公共门面**：用 `ServiceProvider.of(...).getExtensions()`、`getExtension(name)`、`getNewExtension(name, args...)` 或 `XxxClient.create(...)` 作为主示例，并写出真实 SPI 名；不要用实现类的 `new` 当主入口，否则读者会绕过 SPI 直接依赖实现。
- **实现类只在契约缺口出现**：SPI 无法携带配置（如 `ChatClient` 需要渠道凭据、`Engine` 需要数据源）、或需要实现扩展方法（如 `TablesawEngine.load/save`）时，先由 SPI 取实例，再 `instanceof` 窄化，并写明为什么必须这样做。
- **内容以源码为准**：安装坐标、artifact、SPI 名、配置默认值、方法签名、模型 ID、支持/不支持边界都要与源码核对；禁止保留已删除的类名、旧 artifact、旧模型 ID 或“零配置即可用”这类超出实际前置条件的表述。未实测的在线服务、模型和外部程序必须标“未验证”。
- **父目录索引同步**：新增/删除模块后，根 README 的模块总数、分组标题数量和父 README 的表格行数必须同步；未登记到父 POM 的叶子模块要明确标注，不能用“根 reactor 已包含”混淆。
- **依赖表必须写清来源**：`dependencyManagement` 与根 POM 的 `<dependencies>` 是两回事——前者**只管理版本，不引入依赖**。README 依赖表里出现的每个坐标都要能回答「它从哪来」：本模块 `pom.xml` 直接声明、父 POM `<dependencies>` 继承（本仓根 POM 只有 `lombok`、`jsr305`），或经某个 starter 传递（如 `org.slf4j:slf4j-api` 由 `utils-support-common-starter` compile 传递）。**禁止写「由父 pom 管理」「顶层管理」这类含糊口径**——会把版本托管误读成依赖引入。
- **文档自查**：交付前至少跑本仓库 README 链接/编码检查，并确认代码块里的 `com.chua` import 能解析到源码或已发布制品；链接通过、编译通过不等于内容完整。

## 重排 / 内容审核 / 艺术二维码（2026-11-30 定版）

- **重排与内容审核走门户**：契约与门户在 `com.chua.common.support.ai.rerank` / `ai.moderation`，本地 ONNX 实现在 `utils-support-deeplearning-onnx-starter`（SPI 名 `bge`/`onnx`、`toxic-bert`），模型按「嵌入式 + downloadUrl」注册；业务侧只依赖门户，不直接 new 实现。
- **RAG 重排是可选段**：`RagClientSetting.rerankClient` / `rerankTopN` 与 `RagClient.rerank(...)` 驱动查询管线 `filter → rerank → generate`；未配置或重排异常时保持向量召回顺序（fail-open），不得让问答整体失败。
- **艺术二维码轻量实现** = `utils-support-zxing-starter` 的 `ArtQrRenderer`（纯 Java2D + ZXing 回读校验，纠错 H，扫不出来直接抛异常）。ControlNet QR / QR LoRA 需要 ControlNet 残差 UNet 或 LoRA 权重合并，现有 ONNX Small SD（UNet 仅 `sample/timestep/encoder_hidden_states` 三输入）与 PyTorch 模块（无 diffusion 管线）都不具备，不得在现有模块里伪造。

## 图片 AI 检测门户（2026-11-26 定版）

判断「一张图是否 AI 参与」的唯一入口 = `com.chua.common.support.ai.image.AiImageDetector`（本层）。默认实现 `HeuristicAiImageDetector`（`@SpiDefault` + `@Spi("heuristic")`）只做委托，判定口径仍由 `PhotoMetadataUtils.analyze` 决定，不得在门户里另写一套判据。

- **取实例只走 `AiImageDetector.create()` / `create(String)`**，禁止 `ServiceProvider#getPriority()`。实测：同时注册 `heuristic`（`@SpiDefault`，order 0）与一个 order 100 的实现后，`getExtension("")` 仍返回 heuristic，而 `getPriority()` 返回 order 高的那个——`@SpiDefault` 只保护默认路径，`getPriority()` 完全按 `@Spi(order)` 排序。
- 模型实现（如 onnx `deepfake-detector`）由对应引擎 starter 注册，**不得标 `@SpiDefault`、不得抬高 order 抢默认**；模型未就绪时 `available()=false` 且 `detect()` 返回 `AiImageDetectResult.unavailable(...)`，不抛异常。
- 结论用 `AiImageVerdict` 枚举而不是中文文案；`NO_AI_SIGNAL` 语义是「没发现痕迹」，**不等于「人工创作」**，上层不得渲染成「人工」。
- 启发式实现 `aiProbability` 恒 `null`（不产出校准概率）；需要概率走模型实现。
- **扁平路径阈值与临界带必须成对调整（2026-11-26 定版）**：`FLAT_STD_MIN` / `FLAT_SAT_MIN` 现为 8/8，且 `tex ∈ [0.20, 0.25]` 内谱峰缺失时会补跑一次扁平路径（命中仍只算「疑似」）。放宽这两个闸门的唯一凭据是「界面截图负样本误报数 = 0」——实测近灰度截图 sat 仅 1.4~4.4，`sat ≥ 8` 仍有 2 倍余量；把 sat 降到 4 以下会立刻把这类截图打成 AI，禁止再降。照片路径「谱峰为主证据」的结论不变（绝区零人类插画 ρ=0.989 仍须判「未发现」）。
- **C2PA 清单字段提取（2026-11-26 定版）**：PNG `caBX`、JPEG APP11、WebP `C2PA` 三种承载统一走 `parseC2pa(byte[])` → `C2paInfo`，对 JUMBF 做**不建树的宽松 CBOR 文本扫描**（只解码 major type 3 文本串，`isPrintableText` 过滤二进制误命中），读 `digitalSourceType` / `softwareAgent{name,version}` / `claim_generator_info{name}` / 旧版 `claim_generator`。**两个安全阀不可去掉**：① `softwareAgent` 只在来源类型属 AI 或代理名命中 `GENERATOR_STRONG` 时才算生成器（否则相机/修图软件签发的凭证会被误报成 AI）；② 取不到的字段一律留空，禁止拼猜。`when` 与 `c2pa.actions` 未透出（`Report` 契约无对应字段）。

## 动态 SPI 生命周期（2026-11-26）

- OSGi 注册对象由框架持有；SPI 查询、代理调用、枚举与优先级入口必须读取当前注册视图，不得另建插件实例或永久缓存动态结果与 miss。
- `@SpiDefault` 默认选择与 `getPriority()` 排序是两个契约。框架托管的默认对象不得进入静态默认缓存或保活缓存；尤其要回归「扩展名未命中 → 默认插件 → 卸载」这条回退路径。
- **`ServiceProvider#getExtensions()` 返回大写扩展名**，而 `getExtension(name)` 查询大小写不敏感——探针断言集合成员必须用大写，否则假红（`MultipartParser` 实测返回 `[FILEUPLOAD, JDK]`，小写 `jdk`/`fileupload` 仍在 `getExtension` 命中）。同一实现注册两个 `Spi` 名时扩展名必须保持唯一。
- 宿主桥与 resolver 统一复用 `ServiceDefinitionUtils.buildDefinitionAlias(...)`，保留 `SpiOrder`、`Spi.order`、`SpiDefault` 等元数据；上层不得再手工拼一套注解解析规则。
- 真实 Felix 的普通 bundle 事件异步投递。生命周期验收须在有界时间内等待服务可见/消失，再断言实例身份与业务结果；仅等 `Bundle.start()` 返回不足以证明发布链已完成。

## AgentScope 离线验证与路径边界（2026-11-29 复验）

- **SDK 2.0.4 原生 `LocalFilesystem` ROOTED 模式存在符号链接越界**：原探针区外读写均成功，保留该复现；应用装配改用 `ContainedLocalFilesystemSpec`，复用 common 的 `PathContainment`，直接操作委托 SDK，目录搜索在读取内容前校验真实目标。ROOTED/SANDBOXED 拒绝区外、悬空和循环链接；额外授权根仍须词法路径与真实目标落在同一个根内；UNRESTRICTED 保留原语义。
- **路径边界只写一份**：产品 `WorkspacePathResolver` / `SessionWorkspaceResolver` 同样调用 `PathContainment`。配置根可为可信别名，账号/public/terminal 归属目录及默认删除目标不能借链接映射到另一目录；普通子路径可使用根内链接。离线使用真实 SQLite/MyBatis-Plus 与产品设置服务及解析器完成 84 项，未接业务库。AgentScope 文件系统 82 项含 8 项 shell 配置对象检查，HITL 78 项；详见报告 §12，不代表线上验收。
- **保留 SDK 装配语义**：overlay 上下层、namespace、shared workspace、project-writable 路由和 shell 实例继续复用 SDK；shell 超时、输出上限、环境继承、cwd 与 id 只做对象检查，没有执行命令。文件工具边界不约束 shell，也不消除检查后目录被并发替换的竞态，不提供操作系统沙箱。
- HITL 恢复必须保存完整 `ToolUseBlock` 与 replyId；同批已放行工具保存为 `ALLOWED`，避免部分批准后重复裁决。真实 SDK 参数校验读取原始 JSON `content`，离线构造调用时只有 `input` 不够；文件工具返回的 JSON 文本须解码后再比较换行内容。
- 离线恢复验证可用仅覆写 `isReturnDirect()` 的包装器委托真实 SDK 文件工具，避免工具结束后进入模型/网络调用；此结果不代表 HTTP `/v2/chat/resume`、确认卡或 194 部署已通过。证据与未完成项见 [AI控制台Agent能力验收 §12](D:/ch/验收报告/AI控制台Agent能力验收.md)。

## 原生 CLI Agent 进程所有权（2026-11-30）

- `CliAgentProcess` 不直接 `new ProcessBuilder`：一律经 `CmdExecutors.getExecutor()` 的 `CmdExecutor#open(..., listener)` 会话启动；监听器在进程创建前登记，避免首行 JSON 事件（线程/会话标识）落在注册窗口之外。
- 子进程环境用 `CmdOptions.withEnvironmentInheritance(false)` + 本模块白名单快照，只注入渠道凭据；`null` stdin 必须关闭管道，让读取标准输入的子进程得到 EOF。
- 超时由会话看门狗主动关闭并置 `TIMED_OUT`；取消与关闭必须整树终止（`supportsTreeTermination()=true`），不能只杀直接子进程。
- 离线验证：`temp/cmd-session-probe/{CmdSessionProbe,CliAgentProcessProbe}.java`，真实 `pwsh` 子进程 32/32 + 10/10；不等同真实 codex/claude 二进制或线上验收。
- **Codex 0.172 实测口径（2026-11-30）**：`codex exec` 已不接受尾部 `-`（报 `unexpected argument '-'`），省略 prompt 即读 stdin；`--config` 的多词值（如 `developer_instructions="You are ..."`）会被拆成多个参数（报 `unexpected argument 'are'`）。**编码口径 = JSON 基本字符串 + 把字面空格写成 TOML `\u0020`**（TOML 解码回空格），可承载撇号、引号、换行、`'''` 和 20K 长文本；只把空格包进双引号、或只用 `'''` 字面量，都会在某个输入上被拆词。`AgentDefinition.mcp` 的布尔默认 `true` 只是元数据，不得据此拒绝只读 CLI；要拒绝的是显式 `mcpManager(...)` / `mcp(true)`。`AgentExecutionSettings` 默认 `shell_tool=true` 对 `native-read-only` 运行时必须跳过开启，否则平台默认配置会中断 Codex 会话（common-ai HEAD `51b0a055f` 已按此修复，`ConfigApplyProbe` 2/2）；但 **Codex 自己的 `features.shell_tool` 不能关**——文件读取通过 `command_execution`（`Get-Content`）完成，实测 `shell_tool=true` + `sandbox_mode=read-only` 可读、写入被沙箱拒绝（`Access to the path ... is denied`），关掉 `shell_tool` 等于连读取通道一起关掉。Codex 的临时 `{"type":"error","message":"Reconnecting... 429..."}` 不是终态失败，只有 `turn.failed` 才是；解析器必须在 `turn.completed` 后忽略临时 error，否则成功回合会被误判。协议探针已覆盖会话 ID、文本增量去重、工具开始/结果、usage/cache、非法会话与快照替换（34/34）；生命周期探针覆盖缺工作区、空/超大 prompt、并发回合、同会话锁、运行中关闭（3+2+2+3 全过）。**主机技能仍未隔离**：`--ignore-user-config` + 隔离 `CODEX_HOME` + `features.skip_host_skill_discovery=true` 仍会加载 `~/.agents/skills`，把 `HOME`/`USERPROFILE` 指到隔离目录也无效且引入 PATH 别名警告（已回退）；不要把“声明无平台技能”当成主机技能不可见。默认状态目录已改为用户主目录的 `~/.chua/agent-cli`（可用 `deeplearning.agent.cli.state-dir` 覆盖），PATH 别名警告消失；`-Ddeeplearning.cli.codex-cli.model-catalog=<path>` 已支持并进入 argv。**Codex 0.172 已移除 `wire_api="chat"`，只支持 `responses`**；chat-only 网关不能直接接入，需要网关提供 Responses 端点，不要再加 `wire-api=chat` 覆盖项。**隔离配置会丢失自定义模型目录**：目录外模型可能回落到无工具元数据，模型工具能力不能靠模型名猜。magpie 的 `group/gpt-6.1-sol` 可能 401 `USER_INACTIVE`、SiliconFlow 402、OpenRouter 401、WorkBuddy 403；`opencode-go/hungerg-free` 曾可用后 410 下线，`opencode-zen-free/mimo-v2.6-flash-free` 完成 system/生命周期/Unicode/命令行/部分超时后触发 429（至 12-02 07:59），`cline/nvidia/nemotron-3.5-lightning-free` 用于最终适配器读写验证。任何依赖模型的结论都不能用静态/进程测试替代。
- **Codex Windows 沙箱与安全边界（2026-12-01 补）**：隔离 `CODEX_HOME` 下 `windows.sandbox="elevated"` 因缺少 provisioning 报 `timed out connecting runner pipe-out`；不显式设置时 `exec_command` 被 policy 拒绝；`windows.sandbox="unelevated"` 可执行，适配器已在 Windows 上显式设置。**只读沙箱只拒绝写**：实测可读工作区外 `C:\Windows\win.ini`；外网 `example.com` 被阻断（curl 7/000），仅本机回环 `127.0.0.1` 可达（200）；`shell_environment_policy.inherit="none"` 只清环境变量。不要把 `native-read-only` 当成工作区隔离或无本机访问。`workspace-write` 可正常写工作区（测试文件已清理）。用 `cline/nvidia/nemotron-3.5-lightning-free` 实测适配器 `read` 读到 token、`readonly` 文件未创建、越界读成功、外网阻断；`turn.failed` 必须透出脱敏、压平、≤600 字符的 `error.message`（410/401/402/403 可诊断），不能只回通用“unsuccessful turn”。扩展场景：损坏 `native-session` 被拒、含空格/中文工作区可用、状态目录覆盖生效、system 正文 `SYSTEM_MARKER_42` 到达、Unicode prompt 原样返回、命令行无密钥/prompt、超时前已有输出，均通过。**主机技能仍无法关闭**：`skills={}`、`skills.enabled=false`、`skip_host_skill_discovery=true` 都无法阻止 `~/.agents/skills` 加载；需要独立 Windows 用户/OS 级隔离或上游开关。`cline` 模型的 resume 命令确实使用保存 UUID，但未回忆出前文 token（hungerg/mimo 曾通过），属模型行为。
- **Agent SPI 能力矩阵（2026-12-05 更新）**：SPI 注册项为 `opencode-server` / `agentscope` / `langchain4j` / `claude-code` / `codex-cli` / `antigravity` 六个（三个原生 CLI 叶子 `order=-100`，仅在对应可执行文件已安装时 `available()=true`，不影响默认装配）；旧 `OpencodeAgent` 不在索引中，已 `@Deprecated(forRemoval=true)`，仅二进制兼容。**决策能力三实现全接**：`opencode-server` 补 `decision-tool`（`OpencodeProjectConfig` 的 remote MCP 条目），`claude-code` 补 `decision-tool` + `decision-risk`（`--permission-prompt-tool` 真实审批回调），`codex-cli` 补 `decision-tool` + `decision-risk`（两者都经进程内 MCP 桥暴露；风险审批工具由模型在需要审批时调用，裁决器按平台统一 `AgentRiskAdjudicator` 判定，`CONFIRM_REQUIRED`/异常/空裁决一律失败关闭为 deny，不改 `--ask-for-approval` 非交互语义）。`claude-code` / `codex-cli` 继承基类补齐 `mode:AUTO` / `mode:ROUTER` / `mode:PLAN_AND_EXECUTE`（CLI 本地编排兑现：主回合解析 `[[DELEGATE:<id>]]` 委派标记后代执行子 ChatClient，PLAN 两阶段=规划回合透出计划+执行回合注入计划），探针 `OrchestrationProbe` 31/31`opencode-server` 已补齐 `memory` / `retry` / `plan-task-limit`（宿主侧长期记忆检索注入与轮次回写、仅「整轮无进展」失败重试、计划子任务上限写进本轮提示约束）与 `mode:PIPELINE` / `mode:FAN_OUT`（复用 `AgentTaskOrchestrator` 适配层编排），能力位 21/21；`agentscope` 21/21；`langchain4j` 补齐 `runtime-state` 后 21/21。桥 = `com.chua.common.support.ai.mcp.AgentToolMcpServer`（进程内 streamable-HTTP MCP，JDK `com.sun.net.httpserver` + JSON-RPC，零新依赖，只监听 127.0.0.1 随机端口 + 一次性 Bearer 令牌），工具执行仍在宿主 JVM，凭据不下发子进程；`AgentDecisionMcp` 收敛三处原生配置形态，`AgentPermissionPromptTool` 把 `AgentRiskAdjudicator` 翻成 Claude 权限提示协议（`CONFIRM_REQUIRED`/异常/空裁决一律失败关闭为 deny）。离线探针 `temp/agent-decision-bridge`（`DecisionBridgeProbe` 65/65 + `OpencodeBridgeProbe` 10/10；真实 `codex mcp list` 已识别该条目）。`AgentMatrixProbe` 对 4 个可构建实现 32/32 PASS。全功能一致不是目标：需要全能力选 agentscope/langchain4j，禁止给 CLI 补假能力位。common 已实现 `AgentRouter`/`CapabilityAgentRouter` 能力选择内核（`AgentRouterProbe` 13/13：显式不满足拒绝、允许回退、自动/大小写/不可用/无候选）；Spring 侧已在 `AgentProviderFactory#createAgent(preferred, required, allowFallback)` 落地，并接入主聊天、托管子 Agent、运行实例与主 Agent 创建路径（`CapabilityRoutingProbe` 对真实 SPI 目录 11/11：自动按记忆/决策能力选实现、显式 `codex-cli` 保留 `mode:SINGLE`、显式 `codex-cli` 拒绝 `mode:ROUTER`、未知能力拒绝、SINGLE 正常解析）；能力目录按 30 秒 TTL 缓存（构建约 360ms，缓存后带路由创建平均 60ms）。AI 宿主 POM 已显式引入 langchain4j starter（根 POM 统一版本），目录里 5 个实现全部可用。复杂度模型路由（`agent_complexity_routing` / `agent_simple_model` / `agent_complex_model`）已实现：只在请求未指定模型或使用平台默认模型时按问题复杂度选模型，`resume` 不重路由，`ComplexityRoutingProbe` 11/11。

- **Antigravity CLI（`agy`）适配（2026-12-10）**：`AntigravityAgent`（SPI `antigravity`，order −100）走官方 headless 协议——`--input-format stream-json` 从 stdin 读一条 `{"event":"user","message":{"content":...}}`，`--output-format stream-json` 解析 NDJSON `init` / `step_update` / `result`，`--conversation <uuid>` 按原生 `conversation_id` 续聊，`--model <agy models 的 slug>` 固定模型（未知 slug 显式失败、不回退）。账号 keyring 鉴权，所以 `requiresChannelKey()=false`（渠道 key 可空；`runtimeNamespace` 不再对 null key 做 sha256，否则 NPE）。进程内 MCP 桥写入**工作区** `.agents/mcp_config.json`：`serverUrl` + `Authorization: Bearer`，并对桥内每个工具标 `"eager": true`（Antigravity 默认懒加载只给工具名，还要读 schema 文件经 `call_mcp_tool` 转发）；回合结束只回滚本会话条目，用户其它 MCP 条目保留。`AbstractCliAgent` 为此抽出四个扩展点（`requiresChannelKey` / `stdinPayload` / `beforeNativeTurn` / `afterNativeTurn`）并把 `collectAnswerText` / `accumulateUsage` 改为 `protected`。不声明 `shell-control` / `native-read-only`（没有关闭命令工具的开关，`--sandbox` 也不是只读工作区保证）。本机未安装 `agy`，**真实链路未实测**；适配器行为由 `AntigravityAgentTest` 6/6（真子进程 + 假 agy 脚本，只替换外部二进制）覆盖。

## 协议转换连接器与 Agent 连接器接口（2026-12-10 定版）

- `TransferCapability` 新增 `toolCall` 能力位（第六个组件，缺省 **false**）：表示连接器会转换工具定义（`tools` / `tool_choice`）与工具调用（`tool_calls` / `function_call` / `tool_use` / `functionCall`），而不是丢字段；**只有真正实现了转换的连接器才声明 true**。`HttpTransferConnector` 是字节中继，工具随原报文透传，声明 true。
- 五个协议转换连接器已实现双向工具映射：Chat↔Responses（嵌套↔扁平、`tool_calls`↔`function_call`、`tool` 消息↔`function_call_output`）、Claude→Responses（`input_schema`→`parameters`、`tool_use`/`tool_result`）、Gemini→Responses 与 Responses→Gemini（`functionDeclarations`/`functionCall`/`functionResponse`）。
- `TransferChatClient` 保存 `addUserHistory` / `addAssistantHistory` / `history` 的历史并重建到每帧请求（桥接不经过 delegate 的请求实现），同时下发 `tools` / `tool_choice`，在 STOP 帧回传 `toolCalls`；`newChat()` 清空历史。**不回放历史会让多轮与工具结果在桥接处丢失。**
- `Agent` 新增 `connector(TransferConnector)` / `connector()`：`agentscope` 与 `langchain4j` 在 `chatClient(..)` 处用 `TransferChatClient.wrap(client, connector)` 包装（先设连接器再设客户端、或反过来都能包上）；`opencode-server` 与原生 CLI 由子进程自行发起 HTTP，不适用连接器，走默认 `UnsupportedOperationException`。
- 验收：`utils-support-common-starter` 的 `TransferConnectorToolCallTest`（8/8，门户层断言能力位与双向工具映射，用真实报文形状、不打桩）。
- **CLI 长期记忆注入必须双层回退（2026-12-10 修复）**：`injectMemory` 只用 `search(本轮输入)` 时，追问「刚才让你记住的暗号」与原文无共同词 → 注入为空（实测 claude-code 无法回忆）。定版：未命中时按 `businessSession` 取 `listBySession`，无会话再取同一 Agent 的最近 `raw` 记忆（最多 5 条）；`agentId` 为 null 的历史条目视为可注入（旧数据兼容）。实测 claude-code 两轮回忆通过。
- **agentscope 预算熔断必须在 acting 内（2026-12-10 修复两处）**：① 只在重试循环边界检查会让整批工具一起放行（`maxToolCalls=1` 实测 3 次未熔断）；`AgentToolGateMiddleware` 现按「本批之前已用 + 本批已放行」逐个拒，配额耗尽补 `RequestStopEvent` 停止本轮。② 同步结果的 `metadata` 不能用 `Map.of`（不可变），否则 `attachUsageSnapshot` 追加 `usage` / `budgetExceeded` 被静默吞掉；实测修复后 `budgetExceeded=true`、`calls=1`、`toolCalls=2`。
- **CLI 上下文压缩（2026-12-10 定版）**：`AbstractCliAgent.compressionConfig(enabled)` 原先直接抛 `UnsupportedOperationException`（原生 CLI 自管历史，宿主无法改写）；现改为宿主自管——启用后适配器维护对话记录（`hostTranscript`），每轮把「早期摘要 + 最近消息 + 本轮输入」重建为完整提示发给子进程，**并关闭 `--conversation` 原生续接**（摘要与原生历史叠加会让压缩失效）；摘要与裁剪由 `AgentContextCompressionService` 生成。未启用时保持原生会话行为不变，`supportedFeatures` 补 `compression`。验收：`AntigravityAgentTest` 8/8（跨轮出现【早期对话摘要】块、压缩模式不传 `--conversation`）；真实 Agnes 链路 claude-code `compression` 2/2。
- **主从编排（主 Agent + 子 Agent）两条硬约束（2026-12-10 定版）**：① `AgentBackedChatClient.chat()` 订阅事件流后**不能在 finally 关闭子 Agent**——订阅是异步的，流还没执行子 Agent 就被关掉，编排侧只拿到空答复且子进程一次都没起（实测 Antigravity 子 Agent `calls=0`、PIPELINE 输出全空）；关闭只能放在流终止（`onComplete` / `onError` / 同步抛异常的 catch 分支）。② 主从同/异实现都必须用真实执行路径验收：`SubAgentOrchestrationTest` 4/4（PIPELINE 同实现链式、PIPELINE 异实现、ROUTER 同实现、ROUTER 异实现），断言「前序输出真的传给后续子 Agent」「`selectedAgent` 命中委派目标」「子 Agent 只执行一次」；`AgentTaskOrchestrator` 的 `task.context().apply(...).run()` 必须保留 `.run()`。
- **主从编排门户测试矩阵（2026-12-10 补）**：① `deeplearning-starter`（CLI 叶子，假脚本、确定性）：同实现 / 异实现（Antigravity）/ ROUTER 同异共 4 例；② `agentscope-starter`：同实现 2 例（真实 Agnes，凭 `AGNES_TEST_KEY`，缺失自动跳过）；③ `langchain4j-starter`：同实现（l4j 子 Agent + 测试用最小 `TestChatModel`）与**跨实现**（l4j 主 + agentscope 子）各 1 例。PIPELINE 断言取结构口径（第 2 个子任务 `TOOL_START.toolInput` == 第 1 个 `TOOL_RESULT.toolOutput`），**不要断言模型措辞**；ROUTER 是否委派由主模型决定，只在委派发生时断言目标。`com.chua.common.support.ai.agent.EphemeralAgentRuntimeStateProvider` 已补进 common-starter（独占临时根 + 内存会话，宿主需持久化时注入自己的 provider），三个进程内 Agent 的编译不再缺类。

## 工具结果图片门户（2026-12-02 定版）

- **唯一入口**：`com.chua.common.support.ai.chat.ToolOutputImageHandler`（utils common，SPI）。`function_call_output` 里的 `input_image` 一律经它决定投递方式，不在客户端写死某家网关的限制。
- **实现**：`text`（默认，`@SpiDefault`，图片改写成文字占位，适配只收文本的网关，如 aidock 的 `function_call_output only supports text content parts`）、`follow-up-user`（工具结果只留文字，图片移到紧随的 user 消息）、`inline`（保留 `input_image` parts，仅确认上游支持内联的模型用）。
- **配置**：`-Dplugin.ai.tool-output-image.handler=<name>`；未配置或名称未注册回落 `text`，SPI 索引缺失时直接实例化默认实现，不能让工具结果整体发不出去。
- **接线**：`OpenAiResponsesChatClient`（`function_call_output` 归一化 + follow-up 图片）、`ServiceInstanceManager#responsesContentText`（Responses 文本提取）、agentscope `ChatClientModelAdapter.blocksToText`（工具结果里的 `ImageBlock`/`Base64Source`）共用同一门户；默认路径不会把 `input_image` 写进工具结果。
- **解析**：`ToolOutputContent.parse` 同时接受纯文本与 JSON content parts（`input_text`/`input_image`，兼容 `image_url` 字符串与对象），纯文本走无 SPI 的快路径；解析失败按原文处理，不篡改工具输出。
- **探针**：`ToolOutputImageHandlerTest` 7/7（解析、默认文字化、follow-up、inline、未知实现回落、配置切换）。

## Invoker 统一调用契约（2026-11-30 定版）

`com.chua.common.support.network.invoker.Invoker` 是「一次调用」的统一门面，契约含两类能力，**不支持的一类由默认方法明确抛 `UnsupportedOperationException`**，不得写空实现返回 null：

- **声明式代理** — `create` / `createNew` / `addInject`：注解接口 → 动态代理（`HttpInvoker` / `RpcInvoker` / `IpcInvoker` / `RetrofitHttpInvoker`）。
- **直接式调用** — `supports(InvocationRequest)` / `invoke(InvocationRequest)` / `invoke(request, responseType)`：请求对象进、结果对象出；请求形状由协议自定义（`SoapRequest`、`HttpCall`、`SqlInvocation`），标记契约 `InvocationRequest` 只回答「这是一次调用请求」。

口径：

- **直接式实现一律负 order**（`soap` -10 / `httpclient` -20），保证 `InvokerFactory.getInvoker()` 仍解析到声明式实现，不会把 SOAP / HTTP 客户端当成默认代理。
- **SOAP 不做声明式代理**：Body 根元素的 `targetNamespace` 与 operation 名必须与 WSDL 一致，注解契约没有命名空间字段，猜一个只会得到上游 `soap:Fault`；SOAP 走 `SoapInvoker.create(endpoint).invoke(request)`，未绑定端点时明确抛 `IllegalStateException`。
- **`Engine extends Invoker`**：引擎的直接式调用只接受 `SqlInvocation`（`EXECUTE` / `QUERY` / `QUERY_ONE` / `COUNT` / `EXISTS`），分派到 `executeSql` / `querySql` / `count` / `exists`；实现在 `AbstractEngine`，`JdbcEngine`（及其 MySQL/PostgreSQL/H2/SQLite… 子类）、`InMemoryEngine`、`H2Engine` 全部继承，非 SQL 引擎按 `supportsSql()` 拒绝。
- **不为对象映射另立 Invoker**：引擎已提供 `insert` / `insertBatch` / `getData` 与 `query(Class)` 包装器等对象级能力，够用就复用；再建一个 ORM 调用器会变成同一能力的第二份实现（R4/S0），本层不提供。
- **SPI 索引**：`SoapInvoker` / `HttpClientInvoker` 的索引在 `spring-support-common-starter`，文件名为 `META-INF/extensions/com.chua.common.support.network.invoker.Invoker`（跨包实现必须登记，否则 `getInvoker("soap")` 静默返回 null）。
- **传输层不复制**：`HttpClientInvoker` / `SoapInvoker` 统一走 `spring-support-common-starter` 的 `ChannelHttp`（`getRaw` / `postRaw` 已收敛到 `ChannelHttp.send(method, ...)`），不得另建 `java.net.http` 客户端。

## ChatClient 调用生命周期（2026-11-30 定版）

- `ChatCall` 是一次调用的唯一所有权：`close()` / `fail()` / `cancel()` 竞争同一终态，只有赢家执行 completion；`finish(error)` 用于包装层判断自己是否是终态赢家。取消必须幂等，晚注册的取消动作也要立即执行。
- 带 `ChatCall` 的五参数 `chat(...)` 是流式生命周期入口：实现必须把外部取消连到真实传输，并在完成 / 失败时结算同一个 call；默认实现只用于兼容无取消能力的旧客户端。
- `ConcurrentChatClient` 必须同时覆盖 `chatSync`、`chatSyncWithResponse`、三 / 四 / 五参数 `chat`、`chatAsync` 与 `openCall`；返回流方法不等于完成，释放只能由 STOP / onComplete / error / 取消触发。
- `SwitchingChatClient` 只有在成员真正 STOP 或 onComplete 后才算成功；正文、思考或工具输出之后不得切换成员；同步路径必须原样返回成员的 `ChatSyncResponse`（保留 usage），`openCall()` 返回选中成员的凭据。
- 本地容量失败（`LocalCapacityException`）与取消不是上游健康信号：`ClientCooldownRegistry` 与 `SwitchingChatClient#isMemberUnavailable` 必须排除它们。

## 网络 QPS 压测口径（2026-12-01 定版）

- **QPS 必须两进程测**：服务端与客户端各一个 JVM。同 JVM 时客户端与服务端争抢 CPU，且逐字节读响应头会严重低估——实测 NIO 64 连接从两进程 102,570 QPS 掉到同 JVM 13,854~25,022（5~7 倍），只能用于功能冒烟，不能出容量结论。
- 现成测量台在 `temp/impl-bench/`：`probe/perf/{FastEchoClient,EchoServerMain}.java` + `run-two-process.ps1`；默认 8096、严格校验 HTTP 200/定界/逐字节回显、2 秒预热 + 5 秒计量、首错即停、每实现单独 JVM，结束后优雅停止并核对端口释放。
- **`inlineDispatch` 不得为跑分开启**：NIO 16 连接交替三轮中位 88,002.80 → 66,957.00（−23.9%），写操作串行到事件循环线程的损失大于省下的线程提交；默认 false 是正确口径。
- **共享宿主单轮数字不能做 A/B**：至少 3 轮交替顺序取中位，并在报告中写明空闲物理内存与窗口长度；本机 free 从 17 GiB 掉到 2.7 GiB 时同实现可差 2 倍以上。
- 当前 NIO 剩余分配热点（JFR）：请求体数组 44%、请求头值字符串 ~15%、虚拟线程提交 ~7%、每请求链对象 ~2%。去掉它们分别需要改 `getBody()` 所有权、`headers` 契约与线程模型，属 API 变更，未获批准不得为实现跑分擅改语义。
- **Armeria 不在 HTTP 性能验收范围**（2026-12-01 用户决定）：不再安排 Armeria 的 QPS 测量与优化，历史数据保留在报告中。
- **Vert.x 5 的 HTTP server 单实例只用一个 event loop**：默认单实例会把所有连接压在 `vert.x-eventloop-thread-0`，64 连接实测只有 4~8K QPS（p50 7~12ms）。正确做法是同一端口创建多个共享监听的实例，且每个实例必须在**独立线程**里 `runOnContext` 后创建——Vert.x 对非 Vert.x 线程按 threadId 做 sticky event-loop 绑定，同一线程多次调用仍落同一个 loop。`VertxHttpServer` 已按 `min(cores,8)` 启多实例（`-Dplugin.vertx.http.instances` 可覆盖），A/B 交替三轮中位 8,096→13,467，隔离窗口单轮达 25~28K；新增实例数不再线性提升，默认按核数即可。**QuarkusHttpServer 用的是同一套 Vert.x HTTP server，同病同治**（`-Dplugin.quarkus.http.instances`），64 连接中位 10,102→40,048（+296.4%）；两处共享监听均已在 Windows 验证 4/8 实例同端口启动，CORS/上传/WebSocket/SSE 回归 4/4。

- **QPS 优化定版（2026-12-01 晚，64 并发、1 KiB echo、两进程）**：NIO 中位 **100,490**（最高 105,480）、AIO **37,735**、Vert.x **16,011**；`errors=0`。**Vert.x 的天花板不在适配层**：最小 Vert.x 直连（无 Router/BodyHandler）64 并发中位 17,200、最高 17,478，框架版优化后 17,964——已贴住原生上限；服务端内计时（handler 入口→写完成）平均 **164.5 µs/请求**（处理 95.4 + 写回 69.1），JFR 中 CPU 仅约 9%，与 NIO 的约 40 µs 相差 4 倍，属 Vert.x/Netty 自身成本。**三项“看起来像优化”的配置已被 A/B 否决**：`io.netty.allocator.type=pooled`（中位 13,087→11,252）、`-Xmx1024m`、`-XX:MaxDirectMemorySize=1024m`，均无稳定收益，禁止靠调这些参数跑分。
- **Vert.x 适配层可削减项已落地**：`VertxServerRequest` 请求体改惰性物化（只读头链路不再拷贝 body）、`attributes` 与响应头 `ConcurrentHashMap` 改为首次写入才分配、`reset()` 置空不再 `clear()`。4 组 ABBA 交替：QPS 中位 16,745→17,964（+7.3%），CPU/请求 323.6→298.3 µs（−7.8%）。
- **AIO 不要用 JDK 的“带超时异步写”**：`channel.write(src, timeout, unit, ...)` 每次都在通道组超时池建 `ScheduledFutureTask`（含 `Long` 装箱与 `DelayedWorkQueue.siftUp`），实测占 AIO 请求 CPU 的 7–10%。定版做法 = 无超时写 + `writeDeadlineNanos` 记录截止时刻 + 单线程每秒扫描 `liveConnections` 关闭卡死连接，`writeTimeout` 语义不变。另：合并缓冲池的 `ConcurrentLinkedQueue#size()` 是 O(n) 遍历，改原子计数。结果 CPU/请求 52.4→46.2 µs（−12%，4 组配对全部更低），但 QPS 不变——**AIO 受 IOCP 完成回调延迟限制**：IOCP 线程 2/4/8 时 QPS 39,496/39,188/39,285 无差异，且 CPU/请求 × QPS ≈ 2 核（4 核只用一半）；再上台阶需要“响应写回前预读下一条请求”的读前移改造，未做。
- **零拷贝与原地解析口径（2026-12-02）**：`NioServerRequest.feedBufBody()` 在「请求体恰好是解析缓冲剩余内容」时把 body 切片为只读 `bodyView`（零拷贝），`NioServerResponse.end(ByteBuffer)` 持有视图直接写出；AIO 复用同一响应类，>64 KB 头/体分两次写不合并、≤64 KB 合并一次写（小包少一次 syscall）。`NioServerRequest.feedInPlace(ByteBuffer)` 在「请求起点 + 行缓冲无残留 + 堆读缓冲」时把解析缓冲临时绑定到 socket 读缓冲原地解析，消掉「socket 读缓冲 → 行缓冲」那次整段拷贝；不满足条件（含 `useDirectBuffer=true`，解析器依赖 `array()`）回退 `feed()`。**Vert.x 5 已移除公开的 `Buffer.getByteBuf()` / `Buffer.buffer(ByteBuf)`**，零拷贝只能经 `io.vertx.core.internal.buffer.BufferInternal`（`getByteBuf()` / `buffer(ByteBuf)`），必须 `instanceof` 判定 + 回退 null，不得硬绑内部类；`VertxServerResponse` 的 `getBodyView()`/`end(ByteBuffer)` 已按此补齐。**1 KiB 下零拷贝与原地解析对 QPS 都无可测收益**（NIO 原地解析 A/B：QPS 中位 77,478→76,982，CPU/请求 38.98→38.09 µs，−2.3%；`/echo` 与 `/echo-view` 各 3 轮同区间），别把「已零拷贝」当吞吐证据；正确性必须覆盖 echo/echo-view/流水线（一次写完两条）/64KB~1MiB 大报文。
- **I/O 模式矩阵口径（2026-12-02）**：同一探针按 `-Dbench.ioMode=auto|epoll|io_uring` 各 3 轮（64 并发）实测：NIO 83,768 / 89,309 / 90,745；AIO 34,665 / 28,854 / 30,044；Vert.x 10,191 / 11,976 / 11,890；JDK 36,914 / 34,107 / 38,458。差异全在噪声内——Windows 下 Netty 系降级 `netty-nio`（`OS_UNSUPPORTED`）、JDK 系固定传输（`FAMILY_MISMATCH`），**不得据此声称 epoll/io_uring 更快**。完整 36 轮原始数据见 `D:\ch\验收报告\服务验收.md`。**探针传参坑**：`run-two-process.ps1` 的 `-ServerProps "-Dxxx"` 会被 PowerShell 当成参数名而绑定失败（整轮 `requested=auto` 却看不出来），服务端参数一律走环境变量 `BENCH_SERVER_PROPS`。
- **Linux 真机 epoll 收益（2026-12-02，cancon 超算节点）**：最小 raw Netty echo（同 pipeline，只换 `EpollEventLoopGroup`+`EpollServerSocketChannel` ↔ NIO 两件），每 phase 单独起停一个 server、断言实际 channel 类名、3 轮 ABBA、64 连接 / 1 KiB / 预热 3s + 计量 8s、服务端 CPU 取 `/proc/<pid>/stat`（`CLK_TCK=100`）：epoll QPS 中位 **39,004** vs NIO **35,050（+11.28%）**，CPU **25.54 vs 30.06 µs/请求（−15.04%）**，`errors=0`，逐轮 3/3 更高。环境为 CentOS 7 / 内核 3.10.0-957 / 2 核 / JDK 1.8.0_181 / Netty 4.2.21，**不能当生产容量，也不能与 Windows NIO 绝对值横比**。关键方法：epoll 必须断言真实 channel 类名，否则「配了 epoll 实际跑 NIO」看不出来。
- **io_uring 在本栈里「探测得到、无法真正生效」（2026-12-02 定案）**：① `netty-transport-classes-io_uring-4.2.21.Final.jar` 共 94 个 class、**零 `EventLoopGroup`**，`IoUringEventLoopGroup` 根本不存在；它走新 `IoHandler` 体系（`IoUringIoHandler`/`IoUringIoEvent`/`IoUringServerSocketChannel` + `MultiThreadIoEventLoopGroup`），**不能像 epoll 那样换两个类就接上**；② 该 jar 主体是 Java 9 字节码（只有 `IoUring` 类为 Java 8 编译以便探测），JDK 8 加载 channel 类报 `UnsupportedClassVersionError`；③ 唯一声明 `TransportFamily.NETTY` 的实现是 Vert.x，Vert.x 只支持 nio/epoll/kqueue。**故 `IoTransportProvider` 把「可用」与「框架能用」分成 `available()` / `usableBy(family)` 两个口径，`IoUringProvider.usableBy` 恒 false，解析结果记 `FRAMEWORK_UNSUPPORTED`**——禁止再把它报成 `selected=io_uring fallback=NONE`（那是声称一个没生效的后端）。探针 `temp/impl-bench/io-usability-probe.ps1`（SPI 覆盖内置提供者，不需要真内核）双分支各 4/4。
- **共享机测量口径补充**：同一实现同一配置可在数分钟内波动 2–3 倍（NIO 64 并发实测 39.5K–105K），单轮数字不足以判断优化是否有效。判定优化一律用 **ABBA 交替 4 组以上 + 中位**，并同时看**服务端 CPU/请求**（`EchoServerMain` 退出时打印 `SERVER_STATS cpuUsPerReq`）：QPS 不动而 CPU/请求下降，说明瓶颈不在 CPU，不能据此宣称吞吐提升。
- **读兴趣延迟摘除与 TCP 拼帧（2026-12-03 定版）**：`NioHttpServer` 与 `JdkTcpServer` 派发 worker 后**不再无条件摘 `OP_READ`**，只有 worker 在途期间新数据真的到达才摘兴趣；`readCleared` 与 `workerInFlight`/`pendingWrite` 的挂回判定必须在同一把 `key` 监视器内二选一（分开放会读兴趣丢失致连接停摆，或双放行致下一帧与在途 worker 并发）。`JdkTcpServer` 另改成「头体共用连接级读缓冲一次 read + 同读事件内批量派发后续完整帧」，`takeBody()` 复制帧体后把剩余字节前移，保持「下一帧从 0 开始」。ABBA（两进程、1 KiB、64 连接、`errors=0`）：TCP 108,401.9 → **123,037.4**（+13.5%），CPU 29.29 → **23.84 µs/请求**（4/4 轮均值更高，相位 7/8；CPU 8/8 更低）；HTTP 90,672.9 → **104,632.7**（+15.4%），CPU 35.81 → **30.30**（4/4）。回归：TCP 管道/半包/256 KiB 大帧 5/5，HTTP CORS/上传/WebSocket/SSE 4/4。**已否决**：请求头容器换普通 `HashMap<>(16)`（4 轮 ABBA QPS +0.09% 在噪声内、CPU +6.3%，已回退 `Wraps.map(8)`）；别再把「零拷贝/池化/allocator 参数」当吞吐证据。AIO TCP 参考：16 连接 62.5K、64 连接 45.5K（IOCP 回调延迟，连接越多越差）。明细见 `D:\ch\验收报告\服务验收.md` §4.2–§4.4、§5.2。

- **请求方法解析期定型（2026-12-03 定版，NIO 与 AIO 共用）**：`NioServerRequest.getMethod()` 原实现每次调用都 `method.toUpperCase()`（分配字符串）+ `HttpMethod.valueOf()`（`Enum.valueOf` → `HashMap.getNode`），而它每请求被过滤器链、路由、访问日志、CORS 预检调用 2~4 次。现改为**请求行解析时**直接 `resolveMethod(...)` 写入 `methodCache`，`getMethod()` 退化为一次字段读；`methodOrString` 改 ASCII 大小写不敏感匹配（`matchesAsciiIgnoreCase`/`asciiLower`），非标准方法名才回落 `valueOf`；`matchesAscii` 保留给 HTTP 版本判定。JFR 对照：`getMethod` 4.42% → 0%、`HttpMethod.valueOf` 4.18% → 0%、`Enum.valueOf` 4.18% → 0%，而 `HashMap.getNode` 在改动侧仍占 6.11% 且**全部来自请求头查找**（证明不是内联帧归因假象）。**ABBA 口径坑**：A/B 必须建立在同一最终态上，且**两侧所有类都要逐文件比对**。本轮踩了两次：① 早期用 `classes-all-baseline` 当 A 侧（不含 `AioHttpServer` aiofix3），曾误报 AIO +4.78%；② 第一版干净对的 A 侧 `AbstractServer.class` 是 12-02 旧版（28158 vs 28135 字节），把 CPU 收益虚报成 −2.5%~−3.1%。最终干净对（3227 个类只差 `NioServerRequest.class` 一个）：NIO QPS 138,955.1 → 137,595.1（−0.98%）、CPU 26.33 → **25.85 µs（−1.84%）**；AIO（`-Dbench.eventLoops=4`）3 批合并 QPS 136,281.4 → 138,970.7（+1.97%，六对配对 3 正 3 负）、CPU 26.22 → **25.79 µs（−1.64%）**。**QPS 两侧都在噪声内，保留依据是 JFR 链消失 + CPU 两侧同向下降，不是 QPS**。`AioHttpServer` 复用 `NioServerRequest`（`:2115`），一条改动覆盖两条 HTTP 实现。回归 NIO/AIO 各 4/4 PASS；大小写语义 6/6（`get`/`Get`/`hEaD` 正常响应，小写 `options` 走 CORS 返回 204）。**与 `supportPath()` 预解析（已回退）判定口径不同**：那条省的是可被 JIT 内联抹平的虚调用、JFR 占比是归因假象且 CPU 无改善；本条省的是真实分配 + 哈希查找，CPU 两侧同向下降。
- **`headers.clear()` 不要动（2026-12-03 实测）**：JFR 里 `UnifiedMap.clear()` 5.65%（23/23 全来自 `resetForNextRequest() → headers.clear()`）看着很大，但 `Wraps.map(8)` 实际 `table=32`、典型请求仅 5 个 header；微基准 99.27 ns/请求（对照新建 map 73.97 ns），**25 ns 只占总 CPU 27,920 ns 的 0.09%**，JFR 占比同样是采样放大。
- **Server 子类覆盖口径（2026-12-03 盘点）**：读循环优化只对「自有 selector/回调读循环」的子类有效——已改 `NioHttpServer`、`JdkTcpServer`、`AioHttpServer`；`AioTcpServer`（帧 124.8K/管道 122.1K，已高于 `JdkTcpServer` fix2）、`TcpSyncServer`（本就批量读且从不摘 `OP_READ`）、`AbstractProxyServer`（64 KB ThreadLocal）、`HttpProxyServer`（已 `BufferedInputStream`）判为**已达标不改**；`JdkTelnetServer`/`JdkWebSocketServer`/`Socks5ProxyServer` 受协议或线程模型约束不适用；`JdkHttpServer`/`JdkUdpServer`/`FtpServer`/`IpcServer`/`HttpSyncServer`/`SyslogServer`/`WebDavServer` 无自有读循环，不可改。**不要再拿「某子类没吃到效果」当成遗漏**——先确认它有没有自己的读循环。
- **请求派生判定缓存（2026-12-04 定版；过滤器链静态跳过已回退）**：`ServerRequest` 新增 `getHttpVersion()` / `isKeepAlivePreferred()` / `isWebSocketUpgrade()` 默认方法，统一实现落在 `request/RequestHeaderSupport`；`NioServerRequest`（NIO 与 AIO 共用）首次判定后缓存 `byte` 标志并随 `resetForNextRequest()` 失效，`WebSocketProtocol.isUpgradeRequest` 与 NIO/AIO 的 `shouldKeepAlive` 全部收敛到该口径（AIO 旧实现把 `Connection: keep-alive, Upgrade` 误判为不复用，已修正）。过滤器链静态跳过（`DefaultReactiveFilterChain` 的适配器分支 + `StaticReactiveFilterAdapter` 的 `hasDynamicEnabled`/`hasDynamicSupportPath`）**已回退**（commit `85c5a309c`）：B vs B2 同窗口 4 对全负（QPS 中位 101,979.2→94,392.9，−7.4%；配对 −12.8%/−6.1%/−4.9%/−10.5%），JFR 中 `DefaultReactiveFilterChain.doFilter` 变成叶子帧（3.99%），新增 `instanceof` 分支破坏原链内联。**结论：4c/64c 未复现、8c/128c 复现（B3 31.52 µs 在带内，QPS +10.2%）**——4 核/64 连接：回显 A 37.25→B3 36.16 µs（−2.91%，带外），业务 77.97→80.70 µs（+3.51%），业务 6 对 3:3（Z=0）、合并回退前 11 对为 17 对 6:11（Z=−1.213，p=0.3323，95% CI [0.1421, 0.6167]），回显两轮 8 对 5:3（Z=0.707，p=0.7266）方向相反。**8 核/128 连接：回显 A 33.15→B3 31.52 µs（−4.92%），B3 在 [28.99, 33.52] 带内，QPS 123,511.4→136,107.8（+10.20%）；业务 A 107,227.3→B3 108,700.1（+1.37%，CPU 52.22→52.75）**。带比仅用于同配置对照，不作跨平台容量标准。回归：NIO/AIO 各 4/4，连接复用探针 NIO 6/6、AIO 5/6→6/6，业务冒烟 45,203 QPS / errors=0（8 连接）。证据归档：`temp/linux-bench-20261204`（`workflow.out`、`parse-linux.ps1`、`linux-bench.tar.gz`、`README.md`）。**Vert.x 与 Netty 均保留（2026-12-07 用户更正，不剔除）**：HTTP、TCP、HTTP 代理、TCP 代理、UDP 代理全部纳入优化；raw Vert.x 14,694.8 / 300.30、router 14,591.1 / 305.06、适配层 12,709.7 / 327.64 仅作差距基线；raw Netty HTTP 97,724.3 / 52.86、NIO 136,107.8 / 31.52 作为上界参照。

## OpenAI Responses 客户端（2026-12-01 定版）

- `OpenAiResponsesChatClient` 与 `OpenAiChatClient` 并列：前者请求 `/v1/responses`，后者请求 `/v1/chat/completions`；SPI 索引必须同时登记 `openai-response` 与 `openai-responses`，只加 `@Spi` 不加索引等于运行期不可用。
- Responses 请求使用 `instructions` + `input`（message/function_call/function_call_output）、`max_output_tokens`、`functions` 工具；流式按 `response.output_text.delta`、`response.reasoning_*_delta`、`response.function_call_arguments.delta`、`response.completed` 解析，非流式按 `output`/`usage` 解析。
- 认证、代理、额外头、超时沿用 `ChatClientSetting`；`ChatCall` 取消只中断当前请求线程，客户端级 `cancel()` 中断全部在途线程。并发准入仍由账号模块的客户端装饰器负责，不在本客户端内新增。
- 本地协议解析探针 `temp/provider-concurrency/{ResponsesClientChecks,ProtocolRoutingChecks,ProviderProtocolsChecks}`；只做离线 JSON/SSE 与选择策略断言，不代表真实上游验收。

## 代理类实现口径（2026-12-07 定版）

- **`VertxHttpProxyServer` 必须在 `handleProxy` 入口 `front.pause()`**：`httpClient.request()` 是异步的，请求体管道要等下一个 event loop 回合才建立；不 pause 的话 Vert.x 会在这段窗口里把请求体读完丢弃，`front.isEnded()` 变 true，`pipeTo` 只拿到空流——实测所有 POST 经代理后上游收到 0 字节，客户端看到 `200` + `Content-Length: 0`，而 GET（无体）正常，极易误判为「代理没问题」。`pipeTo` 内部自会 pause/resume，不要额外 resume。
- **所有 Vert.x 监听器都必须多实例共享监听**：Vert.x 5 的单个 `HttpServer` / `NetServer` 只用**一个 event loop**，单实例会把全部连接压到 `vertx-eventloop-thread-0`（实测代理 4 并发 p50 5.9ms、64 并发 78ms，延迟随并发线性上升）。`VertxHttpServer`、`VertxHttpProxyServer`、`VertxTcpProxyServer` 均已按 `min(cores,8)` 起多实例，开关分别是 `plugin.vertx.http.instances` / `plugin.vertx.http.proxy.instances` / `plugin.vertx.tcp.proxy.instances`。**每个实例必须在独立线程里 `runOnContext`**——Vert.x 对非 Vert.x 线程按 threadId 做 sticky event-loop 绑定，同一线程多次调用仍落同一个 loop。
- **`VertxHttpProxyServer` 必须显式放大后端连接池**：Vert.x 5 把池配置从 `HttpClientOptions` 移到 `PoolOptions`，`DEFAULT_MAX_POOL_SIZE = 5`（`setHttp1MaxSize`），不放大时 64 并发全排队在 5 条后端连接上。用 `vertx.createHttpClient(httpClientOptions, poolOptions)` 传池配置，开关 `plugin.vertx.http.proxy.poolSize`（默认按 `maxConcurrency` 推导、下限 64）。
- **代理类 SPI 单参构造器一律拒绝连接**：`VertxHttpProxyServer(setting)` / `VertxTcpProxyServer(setting)` 的 `targetResolver` 是 `remote -> null`，`AioTcpProxyServer(setting)` 把监听地址当后端。压测/验收必须走带 backend 的构造器或 `setTarget(...)`，否则会静默跑成「拒绝所有连接」。`AioHttpProxyServer` 是透明代理（后端由请求 `Host` 头决定），不需要注入。
- **`AioHttpProxyServer` 必须保留「请求体之后的剩余字节」（HTTP/1.1 管线化，2026-12-08 定版）**：`sendRequest` 旧实现只取 `min(leftover.length, bodyLen)` 当作体前缀，**其余字节直接丢弃**；`afterResponse` 又无条件 `parser.reset()` + 重新 `read`。客户端不等响应就发下一请求（管线化、预发送、部分 SDK 的 keep-alive 预取）时，后续请求会整条丢失，表现为连接错位或挂死。定版：`ClientCtx.pendingReqBytes/pendingReqLen` 保存未解析字节，`issueClientRead` 先 `routeFromPending` 同步解析（命中就不发 read），`afterRequestHeadSent` 的请求体中继要传 `clientOverflowBuf`（响应体方向早就按粘包处理，请求体方向原来漏了，属方向不对称缺陷）。**这条同时是吞吐优化**：一次 read 带回 K 条请求时，后续 K-1 条不再各付一次 read 系统调用与完成端口唤醒。管线化正确性必须按「同一 TCP 段写两条体长度不同的请求、响应按序且长度与体都对得上」验收（`temp/impl-bench/probe-pipeline-order.ps1`）。
- **`AioHttpProxyServer` 结构升级：请求队列 + sender + 响应严格定序（2026-12-08 定版）**：客户端管线化（上一条的 `routeFromPending`）只省了客户端侧 read；结构升级把「向客户端预读」与「向后端发送」解耦——请求进 `reqQueue`，`pumpQueue` 批量序列化进一次后端写（`MAX_BATCH_REQS=16` / `MAX_BATCH_BYTES=1 MiB`），响应严格按请求顺序中继（`inFlight` 计数 + 粘包字节直连）。三个竞态必须防住：① 批量写回调里 `inFlight==1` 条件在 K>1 时首响应无人读取 → 死锁；改用 `readingResponse || relaying` 双标志判断「无响应在途才发起读」；② 半包请求体 `LimitedRelay` 补齐期间挂起的客户端读会把体尾字节当新请求解析 → 加 `partialRelay` 门控；③ `pumpQueue` 换目标时旧后端通道泄漏 → 先 `closeQuietly` 再建新连。`tunnel()`（CONNECT 隧道）接管前先 `closeQuietly(ctx.backend)`。
- **`reqBodySent` 必须每请求清零**：它记录「已发出的请求体字节数」，旧实现只在 `leftover` 非空时赋值；上一个请求把体发完（`reqBodySent == bodyLen`）后，下一个请求若头体分包到达（`leftover` 为空），`reqBodyLeft = bodyLen - 旧值` 会 ≤0，**请求体永远不转发**。表现为 keep-alive 连接上「第一条大请求正常、后续同长度请求体丢失」。
- **实测基线（2026-12-07，本机 4 核、64 连接、1 KiB echo、两进程、ABBA 取中位）**：HTTP 代理 AIO 62,517 QPS / 50.6 µs vs Vert.x 7,089 / 665.9；TCP 代理 AIO 50,505 QPS / 36.5 µs vs Vert.x 50,809 / 62.1（**已追平**）。Vert.x HTTP 代理剩余差距在 `HttpClient` + `pipeTo` 链上，与 VertxHttpServer 适配层既有结论同源；详见 `D:\ch\验收报告\Vertx代理缺陷修复与代理类全覆盖实测.md`。

## 代理 QPS 上限口径（2026-12-07 定版）

- **代理的 QPS 天花板由「两跳 socket」决定，不是解析开销**：JFR 显示 `String.split` 占 40.95%、`toLowerCase` 占 7.62%、`ByteArrayOutputStream` 占 3.81%，但这些全部优化掉之后吞吐仍在噪声内（57K~66K）。真因是每请求要**多一次 read + 一次 write**（两跳），CPU 成本天然翻倍——实测代理每核 27~30K QPS，直连 echo 每核 44~54K。
- **判断代理是否还有优化空间，先看「三方核数是否跑满」**：压测时同时采样客户端 / 代理 / 上游的核占用。若三方都没跑满（实测 5.2 核 / 8.75 可用）而 QPS 不涨、且**并发升高时 QPS 下降、核数下降**，就是回调链串行饱和（每请求 4 次 AIO 完成回调必须依次触发），再调参数无用。
- **IOCP 线程数（`-Dbench.eventLoops` / `aio.http.proxy.threads`）实测 2/4/8/16 四档无差异**（57.3K~60.9K），不要靠加它提升吞吐。
- **本机可用算力只有 8.75 等效核（12 逻辑核，后台常占 7.8 核）**：用 `perf.CpuAvailability` 自旋探针可复现。任何「上游 4 + 代理 8 + 客户端 3 = 15 核」的探针配置都是 1.7 倍超配，数字会被 CPU 争抢压低；正确比例是上游 3 / 代理 4 / 客户端 2。按「代理每核 2.7~3 万」推算，独占 8 核才可能到 21~24 万 QPS。
- **`AsynchronousSocketChannel.write(ByteBuffer[], ...)` 不能用于合并两段写**：JDK 只有带超时的向量写重载（`write(ByteBuffer[],int,int,long,TimeUnit,A,CompletionHandler)`），会在通道组超时池建 `ScheduledFutureTask`——与仓库既有「AIO 不要用带超时异步写」结论同源，属负优化，`onResponseHead` 因此改为复用连接级 `byte[] respHeadBuf` 手工拼接。
- **锁步客户端下 6~8 万是「每请求 4 次完成端口唤醒」的硬上限，不是代理实现的上限（2026-12-08 定版）**：直连 echo（每请求 2 次唤醒）稳定 15.7 万，两跳中继/代理（每请求 4 次）稳定 6.1~6.5 万，比值恰为 2；两条**完全独立**的两跳链路合计仍只有 6.3 万、单链路也是 6.2 万，证明限制在整机而非单链路。锁步下 p50 从 235µs 涨到 821µs 而 QPS 不变，是典型饱和队列——**加并发不会提升吞吐**。
- **支持 HTTP/1.1 管线化后同一台机器可到 10 万+**：一次 read 带回 K 条请求后，后续请求直接 `routeFromPending` 解析、不再各付一次 read 系统调用与唤醒（每 K 条只付 1 次读）。实测（本机、1 KiB echo、两进程、`errors=0`）：锁步 78,071 QPS → depth=2 **93,655**（ABBA 各 4 样本中位，+19.96%，CPU/请求 27.3~30.4 → 24.1~29.0 µs）；并发扫描最优 **24~32 连接 × depth 2~4 = 98.9K~105.4K**（w=32/depth=4 峰值 105,366）。
- **结构升级（请求队列 + sender + 响应定序）已落地（2026-12-08 定版）**：在管线化基础上升华——请求进 `reqQueue`，`pumpQueue` 批量序列化进一次后端写（最多 16 条 / 1 MiB），响应严格按请求顺序中继。ABBA 对照（旧版 d2/d4 vs 新版 d2/d4，4 组交替取中位）见报告 §8.5。三个竞态（首响应死锁 / 半包体尾误判 / 换目标后端泄漏）已修并经顺序探针 PASS。功能回归 8 项待跑。
- 报告：`D:\ch\验收报告\Vertx代理缺陷修复与代理类全覆盖实测.md`（缺陷与修复）、`D:\ch\验收报告\代理QPS本机天花板实测.md`（天花板成因、管线化突破与复跑命令）。

## 交付闸门
不反向依赖 `spring-*`；无重复实现；`mvn -o -q compile -DskipTests` EXIT=0；编码 `BOM=0 / U+FFFD=0`。任一项不满足不得声称完成。

## 提交

只提交自己的文件；本仓库变更若影响上层，必须在同批说明中标注需要同步发布的模块。

**推送远端口径（2026-12-02 实证）**：本仓 `origin` 指向 `https://github.com/CHTK001/utils-support-parent-starter.git`，当前网络不可达（直连与经 `127.0.0.1:7897` 代理均 SSL/TLS 握手失败）；真正可用的工作远端是 **`gitee`**（`https://gitee.com/achtk/utils-support-parent-starter.git`），与 `spring-support-api-starter` 的 `origin` 一致。**推送一律走 `git push gitee master`，不要推 `origin`。** 提交前用显式 pathspec（`git commit -F msg -- <paths>`），避免把多会话共享工作区的他方改动一并入库。
