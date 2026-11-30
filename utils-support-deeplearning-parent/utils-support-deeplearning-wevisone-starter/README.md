# utils-support-deeplearning-wevisone-starter

WeVisOne-VL 的远程视觉推理客户端。Java 侧实现 `VlmClient`（SPI `wevisone`），图像和任务通过 HTTP 发给独立 Python 服务。Java jar 不含权重，也不执行本地推理。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-deeplearning-wevisone-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 快速开始

先由运维准备 [python](python) 中的推理服务及模型。业务代码按 SPI 获取 `VlmClient`，不直接依赖实现类：

```java
import com.chua.deeplearning.support.image.VlmClient;
import com.chua.deeplearning.support.image.VlmRequest;
import com.chua.deeplearning.support.image.VlmTask;
import com.chua.common.support.spi.ServiceProvider;
import java.nio.file.Files;
import java.nio.file.Path;

// 枚举当前可用的 VLM 实现；包含 wevisone
System.out.println(ServiceProvider.of(VlmClient.class).getExtensions());

VlmClient client = VlmClient.create("wevisone").model("WeVisOne-VL-2B");
byte[] image = Files.readAllBytes(Path.of("photo.png"));
var result = client.infer(VlmRequest.of(image, VlmTask.DETECTION, "cat\nperson"));
System.out.println(result.text());
System.out.println(result.objects());
```

`VlmClient.create(name)` 内部是 `ServiceProvider.of(VlmClient.class).getNewExtension(name)`，换实现只改 SPI 名。`infer(VlmRequest)` 是接口方法，支持结构化结果；不支持指令式推理的实现按契约抛 `UnsupportedOperationException`。

服务不在默认地址、或需要调整超时/就绪检查时，再用 SPI 实例做一次窄化：

```java
import com.chua.deeplearning.support.wevisone.WevisoneVlClient;

VlmClient client = VlmClient.create("wevisone").model("WeVisOne-VL-2B");
if (client instanceof WevisoneVlClient wevisone) {
    wevisone.baseUrl(System.getenv("WEVISONE_URL")).timeoutSeconds(180);
    if (!wevisone.available()) {
        throw new IllegalStateException("视觉推理服务尚未就绪");
    }
}
```

`baseUrl(...)`、`timeoutSeconds(...)`、`available()` 是 WeVisOne 实现自己的方法，公共 `VlmClient` 上没有；先用 `instanceof` 判断再窄化，避免换实现后强转失败。`available()` 会请求 `/status`，只有服务可达且模型已加载才返回 true。

## 能力和结果

`infer(VlmRequest)` 支持 [VlmTask](../../utils-support-core-parent/utils-support-deeplearning-starter/src/main/java/com/chua/deeplearning/support/image/VlmTask.java) 定义的 11 类指令任务：

| 枚举 | 任务键 | `query` 含义 | 结构化输出 |
| --- | --- | --- | --- |
| `DETECTION` | `detection` | 一个或多个类别，按行分隔 | 每个实例的框 |
| `REFERRING` | `referring` | 一句话指代描述 | 目标框 |
| `POINT` | `point` | 目标描述 | 中心点 |
| `COUNT_BOX` | `count_box` | 待计数目标 | 数量与每个实例的框 |
| `COUNT_POINT` | `count_point` | 待计数目标 | 数量与每个实例的中心点 |
| `SEGMENTATION` | `segmentation` | 指代描述 | 框与二值/概率掩码 |
| `MATTING` | `matting` | 指代描述 | 框与 alpha matte |
| `OCR` | `ocr` | 可空 | 整图文字 |
| `OCR_GROUNDING` | `ocr_grounding` | 待定位文字 | 文字所在框 |
| `VISUAL_PROMPT` | `visual_prompt` | 可空，配合参考框 | 相似目标 |
| `FREEFORM` | `freeform` | 原始自由指令 | 由服务端决定 |

`VlmRequest` 是 record，紧凑构造器校验图像非空、任务非空，并把 `referenceBoxes` 做不可变拷贝。`prompt` 非空时优先于 `query` 透传；视觉提示任务用归一化坐标的 `referenceBoxes`；`decodeMatting` 默认 false，只有分割/抠图需要 alpha matte 时再打开，解码成本较高。

`VlmResult` 返回任务、原始文本、对象、掩码及耗时。框和点采用归一化坐标，绘制时乘以原图尺寸；`targetMissing()` 在模型明确回答 `None` 或「无文本、无目标、无掩码」时为 true；`boxCount()` 只统计真正带框的对象，点任务中的纯点不计入。不要用空字符串推断所有任务的成功状态：自由问答可能返回空文本但仍属成功，定位任务则可能明确回答目标不存在。

## 协议与配置

- `WevisoneHttpClient`：`POST /infer` 发送 Base64 图像、task、query、prompt、reference_boxes、decode_matting；`GET /status` 判断模型是否就绪。
- `baseUrl(...)` 修改服务地址，`timeoutSeconds(...)` 设置正数秒超时，两者都会使内部 HTTP 客户端在下次使用时重建。
- `model(...)` 设置标识；实际加载哪些权重由 Python 服务决定。
- 旧 `understand(image, UnderstandTask)` 仅映射 OCR、OCR_WITH_REGION 和三种 caption；其它 Florence-2 专属任务抛 `UnsupportedOperationException`，请使用指令式入口。
- 服务不可达或返回失败时抛异常；安装客户端不等于模型已部署。

[实现源码](src/main/java/com/chua/deeplearning/support/wevisone/WevisoneVlClient.java) · [返回推理目录](../README.md)
