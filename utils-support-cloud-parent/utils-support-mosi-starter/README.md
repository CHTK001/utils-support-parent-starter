# utils-support-mosi-starter

MOSS 开放平台（mosi.cn）集成模块，通过 `ImageClient` / `TextToAudioClient` 两个公共契约提供云端文生图与语音合成。本模块只做 HTTP 协议适配和结果解码，不含模型权重、不做本地推理。

## 安装

JDK 25：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-mosi-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 快速开始

调用方只依赖公共契约，通过 SPI 名称选择实现；不把 `MossImageClient` / `MossTextToAudioClient` 写进业务代码。API Key 由调用方提供，下面的环境变量只是示例读取方式，模块不会自动读取该变量。

```java
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.audio.TextToAudioClient;
import com.chua.common.support.spi.ServiceProvider;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

String apiKey = System.getenv("MOSS_API_KEY");

// 先看当前 classpath 注册了哪些文生图 / TTS 实现
System.out.println(ServiceProvider.of(ImageClient.class).getExtensions());     // 例: [mosi, moss, ...]
System.out.println(ServiceProvider.of(TextToAudioClient.class).getExtensions()); // 例: [moss, mosi, ...]

// 文生图：SPI 按名称取实现，统一用 ImageClient 调用
try (ImageClient client = ImageClient.create("mosi", apiKey)) {
    BufferedImage image = client.model("moss-image-base-1.0")
            .size(1024, 1024)
            .prompt("一只橘猫坐在窗边，窗外是雨后的花园，柔和的自然光")
            .negativePrompt("nsfw, worst quality, bad anatomy, watermark")
            .seed(42L)
            .steps(30)
            .generate();
}

// 语音合成：voice 必须是上游的 voice id
try (TextToAudioClient client = TextToAudioClient.create("moss", apiKey)) {
    byte[] mp3 = client.model("moss-tts-1.5-flash")
            .voice("94aa4989-c7e9-5007-ae42-ab401823e6c9")
            .language("zh")
            .format("mp3")
            .synthesize("欢迎使用 Moss API。[pause 0.8s]现在开始生成语音。");
    Files.write(Path.of("speech.mp3"), mp3);
}
```

`ImageClient.create(provider, apiKey)` / `TextToAudioClient.create(provider, apiKey)` 内部按 provider 构造对应的 `Setting`，再调用 `ServiceProvider.getNewExtension(provider, setting)`：同一个 provider 名可以对应不同 starter，换实现只改名称，不改业务代码。`ServiceProvider.of(type).getExtensions()` 枚举当前可见名称，`getExtension(name)` 取共享实例，`getNewExtension(name, args...)` 按构造参数新建实例；MOSI 的两个实现都由带 `Setting` 的构造器创建，所以门面的 `create(...)` 是最简入口。

### 需要扩展参数时

`promptEnhance`、`guidanceScale`、`watermark`、`deliveryMethod`、`expectedDurationSec` 是 Moss 实现自己的方法，公共接口上没有。此时仍然先用 SPI 取实现，再对实现类型做一次窄化，而不是在业务里直接 `new`：

```java
import com.chua.mosi.support.image.MossImageClient;
import com.chua.mosi.support.audio.MossTextToAudioClient;
import java.awt.image.BufferedImage;

try (ImageClient client = ImageClient.create("mosi", apiKey)) {
    MossImageClient moss = (MossImageClient) client;   // 仅当 provider 确为 mosi/moss
    moss.model("moss-image-base-1.0").prompt("雨后的花园");
    moss.promptEnhance(true);
    moss.guidanceScale(7.0);
    moss.watermark(false);
    BufferedImage image = moss.generate();
}

try (TextToAudioClient client = TextToAudioClient.create("moss", apiKey)) {
    MossTextToAudioClient moss = (MossTextToAudioClient) client;
    moss.model("moss-tts-1.5-flash").voice("94aa4989-c7e9-5007-ae42-ab401823e6c9");
    moss.deliveryMethod("url");
    moss.expectedDurationSec(8.0);
    byte[] mp3 = moss.synthesize("需要固定时长的语音");
}
```

窄化前应确认 provider 名称，或先用 `ServiceProvider.of(ImageClient.class).getExtension("mosi")` 并判断 `instanceof`；直接把任意 `ImageClient` 强转成 Moss 实现会在换渠道时抛 `ClassCastException`。需要自定义 `baseUrl`、代理等完整设置时，用 `ImageClient.create(ImageClientSetting)` / `TextToAudioClient.create(TextToAudioClientSetting)`，由 `setting.provider` 决定 SPI 名称。

## 功能与边界

本模块为两个公共契约各提供一个实现；业务只认左列接口，右列仅用于了解底层协议：

| 公共契约 | 本模块实现与能力 |
| --- | --- |
| `ImageClient`（SPI `mosi` / `moss`） | `MossImageClient`：`POST https://api.mosi.cn/v1/images/generations` 文生图，同步返回并解码 PNG。 |
| `TextToAudioClient`（SPI `mosi` / `moss`） | `MossTextToAudioClient`：`POST https://api.mosi.cn/v1/audio/speech` 语音合成，同步返回音频字节，另支持异步任务创建与查询。 |

SPI 注册名：

| 接口 | 名称 |
| --- | --- |
| `com.chua.common.support.ai.image.ImageClient` | `mosi`、`moss` |
| `com.chua.common.support.ai.audio.TextToAudioClient` | `mosi`、`moss` |

> **TTS 侧刻意不注册 `moss-tts`。** 该名字属于 `utils-support-deeplearning-onnx-starter` 的本地 MOSS-TTS-Nano 模型（跑 ONNX 权重、无需密钥）。SPI 注册表对同名定义是累加而非覆盖，重复注册会让 `ServiceProvider.getNewExtension` 取到不可预期的实现。

## 文生图参数

| 参数 | 默认 | 约束 |
| --- | --- | --- |
| `model` | `moss-image-base-1.0` | 另支持 `moss-image-sft-1.0` |
| `prompt` | 无 | 必填，最多 4000 字符 |
| `negativePrompt` | 不发送 | 最多 4000 字符 |
| `size` | `1024x1024` | 每边 256–2048 且为 16 的倍数，总像素 ≤ 2097152 |
| `seed` | 不发送 | 0–2^53−1 |
| `steps` | 不发送 | 1–100，写入 `num_inference_steps` |
| `guidanceScale` | 不发送 | 0–10，显式 0 有效 |
| `promptEnhance` | 不发送 | 显式 `true` / `false` 才写入 `prompt_enhance` |
| `watermark` | 不发送 | 省略时平台默认开启可见水印；显式 `false` 才关闭 |

不支持参考图、参考图强度、ControlNet 与异步任务：`referenceImage(...)`、`imageStrength(...)`、`controlType(...)`、`createTask(...)`、`queryTask(...)` 均抛 `UnsupportedOperationException`。`quality`、`style` 是空实现，仅为接口兼容。

请求固定 `n=1`、`response_format=url`；客户端拿到 URL 后再下载并 `ImageIO.read` 解码，因此返回类型是 `BufferedImage`，不是原始字节。生成请求连接超时 30 秒、读取超时 900 秒；图片下载连接 30 秒、读取 120 秒。`appKey` 为空时 `generate` 在发起请求前抛 `IllegalStateException`（不会发送 `Bearer null`）；下载内容无法被 `ImageIO` 解码时抛异常，不会静默返回 null。

## 语音合成参数

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| `model` | `moss-tts-1.5-flash` | `moss-tts-1.0-pro` 仅非流式 |
| `voice` | 无 | 必填，映射为上游 `voice_id` |
| `format` | `mp3` | 写入 `response_format` |
| `language` | 不发送 | `zh`→`Chinese`、`yue`→`Cantonese`、`en`→`English` 等；无法识别按原值透传 |
| `deliveryMethod` | `audio` | `url` 时先取 JSON 地址再下载，最终仍返回字节 |
| `expectedDurationSec` | 不发送 | 大于 0 才写入 `expected_duration_sec` |

`[pause 0.8s]` 停顿标记只由 `moss-tts-1.5-flash` 支持，是否被接受由上游决定。`speed`、`sampleRate`、`temperature`、`seed` 被忽略，Moss 请求没有对应字段。公共接口没有流式方法，`synthesize` 是阻塞调用，不会边生成边返回。

文本为空或缺少 voice 时抛 `IllegalArgumentException`；HTTP 非成功状态抛 `RuntimeException`，消息包含状态码与响应体。

### 异步合成

```java
import com.chua.common.support.ai.audio.TextToAudioClient;
import com.chua.mosi.support.audio.MossTextToAudioClient;
import java.nio.file.Files;
import java.nio.file.Path;

TextToAudioClient spi = TextToAudioClient.create("moss", apiKey);
if (!(spi instanceof MossTextToAudioClient client)) {
    throw new IllegalStateException("moss 实现不可用");
}
String taskId = client.model("moss-tts-1.5-flash")
        .voice("94aa4989-c7e9-5007-ae42-ab401823e6c9")
        .createTask("需要异步合成的长文本");

var task = client.queryTask(taskId);
switch (task.getStatus()) {
    case SUCCESS -> Files.write(Path.of("out.mp3"), task.getAudioBytes());
    case FAILED -> throw new IllegalStateException(task.getErrorMessage());
    default -> System.out.println("仍在处理: " + task.getStatus());
}
```

`createTask` / `queryTask` 在公共 `TextToAudioClient` 契约里有声明，但异步行为由实现决定；这里先用 SPI 取实现再窄化，是为了说明“SPI 选型 + 实现扩展”的组合方式。

`createTask` 优先取响应中的 `id` 或 `task_id`；两者都没有时返回本地生成的 `moss-tts-<uuid>`，该值不能用于真正的远端查询，出现时应先核对上游响应。`queryTask` 失败不抛异常，而是返回 `status=FAILED` 并带 `errorMessage`；成功且响应含 `url` 时会再次下载音频。状态归一口径：`SUCCESS` / `SUCCEEDED` / `COMPLETED` → `SUCCESS`，`FAILED` / `FAILURE` / `ERROR` / `CANCELLED` / `CANCELED` → `FAILED`，`PROCESSING` / `RUNNING` / `IN_PROGRESS` → `RUNNING`，其余 → `PENDING`。

## 配置

没有 Spring 配置绑定。API Key、基础地址与代理由 `ImageClientSetting` / `TextToAudioClientSetting` 提供；两者都是 Lombok `@Builder` 类型，也可先构造再传 `ImageClient.create(setting)` / `TextToAudioClient.create(setting)`。

`baseUrl` 覆盖规则不同：

- **文生图**：填 `https://api.mosi.cn` 或 `https://api.mosi.cn/v1` 都可以。客户端剥掉结尾的 `/v1` 再拼 `/v1/images/generations`，避免 `/v1/v1`。
- **语音合成**：填 `https://api.mosi.cn/v1`。客户端保留该值并拼 `/audio/speech`。

代理只有 TTS 客户端读取：`TextToAudioClientSetting.proxy` 接受 `host:port`，带 `http://` / `https://` 前缀也能解析；格式不是两段时忽略。文生图客户端没有使用该字段，代理需在进程级或 HTTP 工厂层配置。

两个客户端的 `close()` 都不持有需要释放的连接。

## 依赖关系

```
utils-support-mosi-starter
└── utils-support-common-starter
```

## 未验证边界

本文按源码签名与参数校验核对，未调用真实 MOSS 接口，也未验证账号配额、模型可用性、地区限制与上游实际计费。`moss-image-sft-1.0`、`moss-tts-1.0-pro` 仅出现在代码与模型清单中，未实测。
