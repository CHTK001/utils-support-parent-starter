# utils-support-amazon-starter

> 亚马逊云集成模块：**AWS Bedrock 大模型（对话 / 图片生成）**。本模块是 `utils-support-common-starter` 中 `ChatClient`、`ImageClient` 两个 SPI 的 Amazon 实现，通过 SPI 名称 `amazon` 装配。
>
> S3 对象存储已剥离至专用模块 `utils-support-s3-starter`（`S3FileStorage`，`@Spi("s3")`，基于官方 AWS S3 SDK）；本模块不再持有 S3 实现与 `aws-java-sdk-s3` 依赖。
>
> 版本：`4.0.0.51`｜JDK：`25`（`maven.compiler.release=25`，含 `--enable-preview`）｜包名：`com.chua.amazon.support`（含 `.image` 子包）

---

## 目录

- [1. 它是什么 / 不是什么](#1-它是什么--不是什么)
- [2. 核心 API 与速查表](#2-核心-api-与速查表)
- [3. 快速开始](#3-快速开始)
  - [3.1 Bedrock 对话](#31-bedrock-对话)
  - [3.2 Bedrock 图片生成](#32-bedrock-图片生成)
- [4. 配置项](#4-配置项)
- [5. SPI 扩展点](#5-spi-扩展点)
- [6. 构建与依赖](#6-构建与依赖)
- [7. 边界：这些能力不在本模块](#7-边界这些能力不在本模块)

---

## 1. 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 定位 | Amazon/AWS 云能力的 SPI 实现层：Bedrock Converse 对话、Bedrock InvokeModel 图片生成（S3 对象存储已剥离至 `utils-support-s3-starter`） | 不是业务模块，不含任何业务规则、表、Controller |
| 依赖方向 | 只依赖底层 `utils-support-common-starter` 与 AWS Bedrock 相关三方库 | 不依赖任何上层业务 starter，不依赖 Spring |
| 接入方式 | 上层通过 common 层的 SPI 门面（`ChatClient.create(...)`、`ImageClient.create(...)`）按名称使用 | 不直接向业务暴露自有门面或注解 |
| 协议 | Bedrock 走 HTTP（`Authorization: Bearer <appKey>`） | 不含签名 v4 细节定制、不含 IAM/STS 临时凭证体系、不含 S3 对象存储 |

---

## 2. 核心 API 与速查表

本模块共 2 个公开实现类，均为 `@Spi` 注册、`@since 4.0.0.42`：

| 需求 | 入口 | SPI 名称 | 说明 |
| --- | --- | --- | --- |
| AWS Bedrock 对话 | `AmazonChatClient` | `amazon` | 经 `ChatClient.create(setting)` 获取；调用 Bedrock Runtime `Converse` 接口 |
| AWS Bedrock 图片生成 | `AmazonImageClient` | `amazon` | 经 `ImageClient.create(provider, appKey)` 获取；调用 Bedrock Runtime `InvokeModel` 接口 |

> S3 对象存储（含兼容 S3 协议的 MinIO / Ceph / JuiceFS 等）已剥离至 `utils-support-s3-starter`（`S3FileStorage`，`@Spi("s3")`，官方 AWS S3 SDK）。

### 2.1 AmazonChatClient（`com.chua.amazon.support`）

链式配置后调用，均返回 `this`：

| 方法 | 说明 |
| --- | --- |
| `model(String)` | Bedrock modelId；未设置时默认 `anthropic.claude-3-sonnet-20240229` |
| `temperature(double)` / `maxTokens(int)` | 写入 `inferenceConfig`；未设置时默认 `0.3` / `2048` |
| `system(String)` | 系统提示词，写入请求体 `system` 字段 |
| `thinking(boolean)` | 仅保存到本地字段，当前实现不写入请求体（Converse 无顶层 `thinking`；思考强度应走 `additionalModelRequestFields`，本实现暂不支持） |
| `thinkingEffort(String)` | 仅保存到本地字段，当前实现未写入请求体（无实际效果） |
| `smartSearch(boolean)` | 仅保存到本地字段，当前实现不写入请求体（Converse 无联网搜索字段） |
| `skill(SkillManager)` | 技能注入：通过 `SkillPrompt.inject(system, skillManager)` 合并进系统提示词 |
| `addUserHistory(String)` / `addAssistantHistory(String)` / `history(List<ChatMessage>)` | 历史管理：写入请求体 `messages`；设置 `history(...)` 后优先使用外部历史 |
| `addImage(String)` / `session(String)` | 仅保存到本地字段，当前实现未写入请求体（无实际效果） |
| `newChat()` | 清空本地历史与图片 |
| `chat(prompt, Consumer<ChatResponse>)` | 同步 HTTP POST `/model/{modelId}/converse`；依次回调 `START` → `STOP`（完整响应体在 `content`/`fullContent`）或 `ERROR` |
| `chat(prompt, consumer, onComplete, onError)` | 同上，附带完成/异常回调 |
| `chatSync(String)` | 见下方「重要行为」 |
| `getSetting()` | 返回构造时传入的 `ChatClientSetting` |

**重要行为（与源码一致）**：

- `chat()` 是**一次性 HTTP 请求**，不是流式：`STOP` 回调携带 Bedrock 返回的完整 JSON 响应体；非 200 时回调 `ERROR` 并触发 `onError`（不会被当成完成回调），消息形如 `Bedrock API 返回错误: <状态码> - <响应体>`。`authScheme` 显式声明为 `bearer`/`api_key`/`oauth` 而 `appKey` 为空时，在发请求前抛 `IllegalStateException`。
- `chatSync()` 只累积 `STREAMING` 状态的片段，而本实现不产生 `STREAMING` 回调，因此 **`chatSync` 返回空串**；请使用 `chat(prompt, consumer)` 并在 `STOP` 分支读取 `getContent()`。
- 响应体中的 `usage.input_tokens` / `usage.output_tokens` 会被解析为 `AiUsage`（`provider=amazon`，含耗时），附加在 `STOP` 回调上；解析失败仅 debug 日志，不影响结果。
- `addAttachment(...)` / `addAttachmentUrl(...)` 抛 `UnsupportedOperationException`（该服务商不支持文件附件）。
- 超时：连接 30s，读取 90s；支持 `ChatClientSetting.proxy`（格式 `http(s)://host:port`）。

### 2.3 AmazonImageClient（`com.chua.amazon.support.image`）

| 方法 | 说明 |
| --- | --- |
| `model(String)` | Bedrock modelId；未设置时默认 `amazon.titan-image-generator-v1` |
| `size(int width, int height)` | 图片尺寸；未设置时默认 `1024 x 1024` |
| `prompt(String)` / `negativePrompt(String)` | 正/反向提示词（写入 `textToImageParams`） |
| `quality(String)` | 质量等级，仅在显式设置时写入 `imageGenerationConfig`；未设置则不下发（旧默认 `standard` 不在 titan 的合法枚举 `low/medium/high` 内，已修正；枚举口径未实测，标注未验证） |
| `seed(Long)` | 随机种子，写入 `imageGenerationConfig` |
| `style(String)` / `steps(Integer)` | 仅保存到本地字段，当前实现未写入请求体（无实际效果） |
| `generate(String prompt)` | 同步生成：POST `/model/{modelId}/invoke`，`taskType=TEXT_IMAGE`、`numberOfImages=1`；从响应 `images[0]` 解码 Base64 为 `BufferedImage` 返回 |
| `close()` | 空实现 |

不支持的能力（均抛 `UnsupportedOperationException`）：`referenceImage(...)`、`imageStrength(...)`、`controlType(...)`、`createTask(...)`、`queryTask(...)`、`models()`。超时：连接 30s，读取 120s。`appKey` 为空时 `generate` 在发起请求前抛 `IllegalStateException`（不会发送 `Bearer null`）；`images[0]` 无法被 `ImageIO` 解码时抛异常，不会静默返回 null。认证为 `Authorization: Bearer <appKey>`（不含 SigV4 签名），真实 Bedrock 上游未实测。

---

## 3. 快速开始

> S3 对象存储已剥离至专用模块 `utils-support-s3-starter`（`S3FileStorage`，`@Spi("s3")`，官方 AWS S3 SDK，path-style），使用门面 `FileStorage.createStorage("s3", setting)` 不变；本模块不再提供 S3 实现与示例。

### 3.1 Bedrock 对话

```java
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;
import com.chua.common.support.ai.chat.ChatResponse;

ChatClientSetting setting = ChatClientSetting.builder()
        .provider("amazon")                                          // SPI 名称
        .appKey("<Bedrock/API Key>")                                 // 以 Bearer 方式放入 Authorization
        .baseUrl("https://bedrock-runtime.us-east-1.amazonaws.com")  // 可省略，默认即此地址
        .model("anthropic.claude-3-sonnet-20240229")                 // 可省略，默认即此模型
        .build();

ChatClient client = ChatClient.create(setting);

client.system("你是一个严谨的助手")
      .maxTokens(2048)
      .chat("用一句话介绍 Amazon Bedrock", resp -> {
          if (resp.getState() == ChatResponse.State.STOP) {
              System.out.println(resp.getContent());   // 完整响应体（JSON）
          } else if (resp.getState() == ChatResponse.State.ERROR) {
              System.err.println(resp.getErrorMessage());
          }
      });
```

> 注意：本实现的 `chatSync(...)` 不产生 `STREAMING` 回调，会返回空串，请使用上面的 `chat(...)` 回调写法。

### 3.2 Bedrock 图片生成

```java
import com.chua.common.support.ai.image.ImageClient;
import java.awt.image.BufferedImage;

ImageClient client = ImageClient.create("amazon", "<API Key>");

BufferedImage image = client
        .model("amazon.titan-image-generator-v1")   // 可省略，默认即此模型
        .size(1024, 1024)                           // 可省略，默认 1024x1024
        .negativePrompt("模糊、低质量")
        .generate("一只戴着宇航员头盔的猫");
```

---

## 4. 配置项

本模块无 Spring 配置文件、无 `application.yml` 键；全部配置通过 common 层的 Setting 对象以 Builder 传入。

### 4.1 ChatClientSetting（对话，`com.chua.common.support.ai.chat.ChatClientSetting`）

本模块实际读取的字段：

| 字段 | 说明 |
| --- | --- |
| `provider` | 必须为 `amazon`，SPI 装配依据 |
| `appKey` | API 密钥，作为 `Authorization: Bearer <appKey>` |
| `baseUrl` | 覆盖默认地址 `https://bedrock-runtime.us-east-1.amazonaws.com`；末尾 `/` 会被去除 |
| `model` | 默认 modelId（缺省 `anthropic.claude-3-sonnet-20240229`） |
| `temperature` | 默认温度（缺省 `0.3`） |
| `maxTokens` | 默认最大输出 Token（缺省 `2048`） |
| `system` | 默认系统提示词 |
| `proxy` | HTTP 代理，格式 `http://host:port` 或 `socks5://host:port`（仅取 host:port） |

`ChatClientSetting` 中其余字段（`tools`、`topP`、`authScheme`、`routes` 等）在本实现中**未被读取**。

### 4.2 ImageClientSetting（图片，`com.chua.common.support.ai.image.ImageClientSetting`）

本模块实际读取的字段：`provider`（= `amazon`）、`appKey`、`baseUrl`、`model`、`width`、`height`。其余字段（`prompt`、`negativePrompt`、`quality`、`style`、`seed`、`steps` 等）通过链式方法逐次设置，不从 Setting 读取。

---

## 5. SPI 扩展点

本模块是 SPI 的**实现方**，扩展点契约定义在 `utils-support-common-starter`：

| SPI 接口 | 注册文件（`src/main/resources/META-INF/`） | 注册内容 |
| --- | --- | --- |
| `com.chua.common.support.ai.chat.ChatClient` | `extensions/com.chua.common.support.ai.chat.ChatClient` | `amazon=com.chua.amazon.support.AmazonChatClient` |
| `com.chua.common.support.ai.image.ImageClient` | `extensions/com.chua.common.support.ai.image.ImageClient` | `amazon=com.chua.amazon.support.image.AmazonImageClient` |

> S3 的 `FileStorage` SPI（`s3`）由 `utils-support-s3-starter` 提供，不在本模块。

上层获取方式（均来自 common 层门面，本模块不另设入口）：

```java
ChatClient.create(ChatClientSetting);          // 按 provider 走 SPI
ImageClient.create("amazon", appKey);          // 按 provider 走 SPI
// 也可直接使用 ServiceProvider：
// ServiceProvider.of(ChatClient.class).getNewExtension("amazon", setting)
```

模块同时内置 GraalVM `native-image` 配置：`META-INF/native-image/com.chua/utils-support-amazon-starter/` 下的 `reflect-config.json`、`proxy-config.json`、`resource-config.json`。

---

## 6. 构建与依赖

Maven 坐标：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-amazon-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

依赖清单（来自本模块 `pom.xml`）：

| 依赖 | 版本 | 说明 |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | `${project.version}`（4.0.0.51） | SPI 契约、HTTP 客户端、JSON 等底层能力 |
| `org.slf4j:slf4j-api` | 随父 pom | 日志门面 |
| `org.projectlombok:lombok` | 随父 pom（provided） | 编译期注解 |

构建命令（仓库根目录）：

```bash
mvn -o -q compile -DskipTests          # 编译
mvn -pl utils-support-cloud-parent/utils-support-amazon-starter -am clean package -DskipTests
```

> 编译需 JDK 25 并开启 `--enable-preview`（父 pom 已统一配置）。

---

## 7. 边界：这些能力不在本模块

| 能力 | 归属 / 说明 |
| --- | --- |
| SPI 接口与门面（`ChatClient`、`ImageClient`、`FileStorage`、`ServiceProvider`） | `utils-support-common-starter` |
| 其它云厂商（阿里云、腾讯云、华为云、百度、Google、Cloudflare 等） | 同仓 `utils-support-cloud-parent` 下的各自 starter，本模块只做 Amazon/AWS |
| Bedrock 流式（SSE）输出 | 本模块未实现：`chat()` 为一次性 HTTP 请求，`chatSync()` 因无 `STREAMING` 回调而返回空串 |
| 对话文件附件 | `addAttachment` / `addAttachmentUrl` 抛 `UnsupportedOperationException` |
| 图片异步任务、参考图（img2img）、ControlNet、模型列表查询 | `createTask` / `queryTask` / `referenceImage` / `imageStrength` / `controlType` / `models` 均抛 `UnsupportedOperationException` |
| Bedrock 的 IAM 签名 v4、STS 临时凭证、Agent/知识库等高阶能力 | 源码未提供 |
| S3 对象存储（含分片上传） | 已剥离至 `utils-support-s3-starter`（`S3FileStorage`，`@Spi("s3")`），本模块不再覆盖 |
| 业务编排（渠道管理、会话存储、计费等） | 属于上层业务 starter；本模块只提供云能力调用 |
