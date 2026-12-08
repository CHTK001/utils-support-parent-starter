# utils-support-liblib-starter

LiblibAI 星流 ultra 文生图的 `ImageClient` 实现，SPI 名称为 `liblib`。实际实现见 [LiblibImageClient](src/main/java/com/chua/liblib/support/image/LiblibImageClient.java)。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-liblib-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 快速开始

配置对象中的 `appKey` 对应 AccessKey，`secretKey` 对应 SecretKey，两者缺一不可。凭据由调用方提供：

```java
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.image.ImageClientSetting;
import javax.imageio.ImageIO;
import java.nio.file.Path;

ImageClientSetting setting = ImageClientSetting.builder()
        .provider("liblib")
        .appKey(System.getenv("LIBLIB_ACCESS_KEY"))
        .secretKey(System.getenv("LIBLIB_SECRET_KEY"))
        .build();
try (ImageClient client = ImageClient.create(setting)) {
    client.size(1024, 1024).steps(30);
    var image = client.generate("A red fox in a quiet forest, natural light");
    ImageIO.write(image, "png", Path.of("fox.png").toFile());
}
```

## SPI 发现

业务只依赖 `ImageClient`，通过 SPI 名 `liblib` 选择实现：

```java
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.spi.ServiceProvider;

System.out.println(ServiceProvider.of(ImageClient.class).getExtensions()); // 包含 liblib
ImageClient client = ImageClient.create(setting);
```

`ImageClient.create(provider, apiKey)` 只传 AccessKey，无法提供 SecretKey；Liblib 需要两个凭据，所以必须用 `ImageClient.create(setting)` 或在 `ServiceProvider.getNewExtension("liblib", setting)` 中传完整配置。换实现只改 `setting.provider`，业务方法不变。

## 任务与结果

- `generate(prompt)` 提交后每 3 秒查询一次，最多等待 900 秒，成功后下载首张图片并解码。
- `createTask(prompt)` 只提交并返回任务号；调用方持久化任务号，再用 `queryTask(taskId)` 查询，不需要把 Web 请求阻塞到出图。
- 提交使用 `/api/generate/webui/text2img/ultra`，查询使用 `/api/generate/webui/status`。请求 query 自动带 AccessKey、时间戳、随机串与 HMAC-SHA1 签名。
- 下载的图片内容若无法被 `ImageIO` 解码将抛 `RuntimeException`（不会静默返回 null）；结果 `imageUrl` 按上游口径 7 天内有效（未验证），需要持久化时应在 `queryTask` 返回 `SUCCESS` 后尽快下载。
- 宽高钳制到每边 512–2048，默认 `1024x1024`；提示词不能为空且不超过 2000 字符，按上游要求使用英文。
- `steps` 默认 30；`imgCount` 固定 1。
- `model(...)` 仅用于标识，实际提交使用实现内置的 ultra 模板（`templateUuid`）；不会据模型名自动切换到其它 API。

## 参数与超时

| 项 | 默认/范围 | 说明 |
| --- | --- | --- |
| `size` | `1024x1024`，每边 512–2048 | 提交为 `imageSize.width/height`；超出范围按边界钳制，不报错 |
| `steps` | 30 | 写入 `generateParams.steps` |
| `prompt` | 必填，≤2000 字符 | 空或超长抛 `IllegalArgumentException` |
| 提交/查询读超时 | 60 秒 | 连接超时 30 秒 |
| 图片下载超时 | 读 120 秒 | 连接超时 30 秒 |
| 同步轮询 | 3 秒一次，最长 900 秒 | 成功下载首张图；失败或超时抛 `RuntimeException` |

异步任务：

```java
import com.chua.common.support.ai.image.ImageClient;
import com.chua.common.support.ai.image.ImageResponse;

ImageClient client = ImageClient.create(setting);
String taskId = client.createTask("A red fox in a quiet forest, natural light");
// 持久化 taskId，稍后查询；progress 官方未实现，恒为 null，不伪造百分比
ImageResponse status = client.queryTask(taskId);
if (status.getStatus() == ImageResponse.Status.SUCCESS) {
    System.out.println(status.getImageUrl());
}
```

`queryTask` 的 `ImageResponse` 带 `status`、`imageUrl`、`seed` 与 `usage`（积分消耗映射为 `totalCost`）；失败时 `errorMessage` 取上游 `generateMsg`。同步 `generate` 内部就是 `createTask` + 轮询 + 下载，不需要自己再套一层循环。

## 使用边界

`negativePrompt`、`seed`、`quality`、`style` 不会转换成该接口不存在的参数。参考图字节上传未实现，`supportsReferenceImage()` 为 false；不能把平台拥有图生图 API 理解为本客户端已实现图生图。上游进度暂不可用时返回 null，不伪造百分比。账户未开通接口权限时会收到上游错误，引入 jar 不代表账户具备生成权限。

[返回云服务目录](../README.md) · [返回总目录](../../README.md)
