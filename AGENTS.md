# AGENTS.md — utils-support-parent-starter

> **模块边界与依赖铁律：[`../规则.md`](../规则.md)（`D:\ch\project\规则.md`），动手前必须先读并遵守。违反 R1/R2 = S0 严重 bug。**
> 全局规则：`C:\Users\Administrator\.config\opencode\AGENTS.md`；源码编辑红线：`C:\Users\Administrator\.agents\GLOBAL-SOURCE-EDITING-RULES.md`。

## 本仓库定位

**最底层工具库**。依赖方向：`spring-support-api-*` → `spring-support-parent` → `utils-*`。本仓库**不依赖任何上层业务 starter**。

## 三条铁律（摘要，全文以 `规则.md` 为准）

1. **R1 禁止业务穿插**：本仓库不得出现任何业务 starter 的业务规则；上层也不得在自家重写本层已有的能力。
2. **R2 禁止穿透持久层**：跨模块取数只走契约；共享契约优先落在本层（`support/` 下的 SPI / 契约接口）。
3. **R4 缺能力就下沉**：上层缺少通用能力时，扩到本层，而不是在上层再造一份。**同一能力两份实现 = S0**（SPI 会命中错实现）。

## 本层职责

通用工具（HTTP、JSON、缓存、SPI、脚本/迁移、渠道上游契约如 `MagpieSupport` / `ChannelUpstreamProvider` / `ChannelHttp` 等）。新增能力先查本层是否已有同类实现。

## 渠道口径

渠道管理业务属于 `spring-support-account-starter`；本层只提供**契约与工具**，不持有渠道表、不实现渠道规则。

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
- **Codex 0.172 实测口径（2026-11-30）**：`codex exec` 已不接受尾部 `-`（报 `unexpected argument '-'`），省略 prompt 即读 stdin；`--config` 的多词值（如 `developer_instructions="You are ..."`）会被拆成多个参数（报 `unexpected argument 'are'`）。**编码口径 = JSON 基本字符串 + 把字面空格写成 TOML `\u0020`**（TOML 解码回空格），可承载撇号、引号、换行、`'''` 和 20K 长文本；只把空格包进双引号、或只用 `'''` 字面量，都会在某个输入上被拆词。`AgentDefinition.mcp` 的布尔默认 `true` 只是元数据，不得据此拒绝只读 CLI；要拒绝的是显式 `mcpManager(...)` / `mcp(true)`。`AgentExecutionSettings` 默认 `shell_tool=true` 对 `native-read-only` 运行时必须跳过开启，否则平台默认配置会中断 Codex 会话；但 **Codex 自己的 `features.shell_tool` 不能关**——文件读取通过 `command_execution`（`Get-Content`）完成，实测 `shell_tool=true` + `sandbox_mode=read-only` 可读、写入被沙箱拒绝（`Access to the path ... is denied`），关掉 `shell_tool` 等于连读取通道一起关掉。Codex 的临时 `{"type":"error","message":"Reconnecting... 429..."}` 不是终态失败，只有 `turn.failed` 才是；解析器必须在 `turn.completed` 后忽略临时 error，否则成功回合会被误判。协议探针已覆盖会话 ID、文本增量去重、工具开始/结果、usage/cache、非法会话与快照替换（32/32）；生命周期探针覆盖缺工作区、空/超大 prompt、并发回合、同会话锁、运行中关闭（3+2+2+3 全过）。**主机技能仍未隔离**：`--ignore-user-config` + 隔离 `CODEX_HOME` + `features.skip_host_skill_discovery=true` 仍会加载 `~/.agents/skills`，把 `HOME`/`USERPROFILE` 指到隔离目录也无效且引入 PATH 别名警告（已回退）；不要把“声明无平台技能”当成主机技能不可见。默认状态目录在 `%TEMP%` 会触发 Codex 的 PATH 别名警告，生产应设 `deeplearning.agent.cli.state-dir` 到稳定目录。**隔离配置会丢失自定义模型目录**（`magpie-models.json`）：目录外模型回落到无工具元数据，只能文本对话；模型工具能力不能靠模型名猜。magpie 的 `group/gpt-6.1-sol` 可能 401 `USER_INACTIVE`、SiliconFlow 402、OpenRouter 401、WorkBuddy 403；`opencode-go/hungerg-free` 实测可用（偶发 429 后仍完成），但会触发用量限制（本轮 21:35 UTC+8 前不可再用）。任何依赖模型的结论都不能用静态/进程测试替代。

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

## 交付闸门
不反向依赖 `spring-*`；无重复实现；`mvn -o -q compile -DskipTests` EXIT=0；编码 `BOM=0 / U+FFFD=0`。任一项不满足不得声称完成。

## 提交

只提交自己的文件；本仓库变更若影响上层，必须在同批说明中标注需要同步发布的模块。
