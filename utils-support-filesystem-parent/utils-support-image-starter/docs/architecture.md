# utils-support-image-starter · 架构与使用流程

> 由源码与 pom 自动抽取（2026-12-18 快照）：Java 141 个文件；打包方式 `jar`。生成器 `ops/gen-module-arch-docs.mjs`，重跑即可刷新。

## 1. 分层与文件分布

```mermaid
graph TD
  L_Configuration["Configuration · 1"]
  L_Filter["Filter · 64"]
  L_Configuration -.-> L_Filter
```

| 层 | 文件数 |
| --- | --- |
| Configuration | 1 |
| Filter | 64 |

## 2. 包结构（Top 12）

```mermaid
graph LR
  P_com_chua_image_support_filter["com.chua.image.support.filter · 67"]
  P_com_chua_common_support_image["com.chua.common.support.image · 37"]
  P_com_chua_image_support_compression["com.chua.image.support.compression · 11"]
  P_com_chua_image_support_heif["com.chua.image.support.heif · 8"]
  P_com_chua_image_support_filesystem["com.chua.image.support.filesystem · 3"]
  P_com_chua_image_support_imaging["com.chua.image.support.imaging · 3"]
  P_com_chua_image_support_turbojpeg["com.chua.image.support.turbojpeg · 3"]
  P_com_chua_common_support_media["com.chua.common.support.media · 2"]
  P_com_chua_image_support_constant["com.chua.image.support.constant · 2"]
  P_com_chua_common_support_base["com.chua.common.support.base · 1"]
  P_com_chua_common_support_network["com.chua.common.support.network · 1"]
  P_com_chua_image_support_file["com.chua.image.support.file · 1"]
```

## 3. 入口与使用流程


**SPI 索引**（`META-INF/extensions` / `services`）：

| 类型 | 接口 | 条目数 | 文件 |
| --- | --- | --- | --- |
| extensions | `com.chua.common.support.codec.image.ImageDecoder` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.codec.image.ImageDecoder |
| extensions | `com.chua.common.support.codec.image.ImageEncoder` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.codec.image.ImageEncoder |
| extensions | `com.chua.common.support.file.converter.ConvertFileSystem` | 2 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.file.converter.ConvertFileSystem |
| extensions | `com.chua.common.support.file.converter.ImageOperation` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.file.converter.ImageOperation |
| extensions | `com.chua.common.support.file.FileSystem` | 2 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.file.FileSystem |
| extensions | `com.chua.common.support.image.compression.DeflateEngine` | 2 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.image.compression.DeflateEngine |
| extensions | `com.chua.common.support.image.compression.ImageCompressor` | 3 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.image.compression.ImageCompressor |
| extensions | `com.chua.common.support.image.compression.PaletteQuantizer` | 2 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.image.compression.PaletteQuantizer |
| extensions | `com.chua.common.support.image.filter.ImageFilter` | 54 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.image.filter.ImageFilter |
| extensions | `com.chua.common.support.network.protocol.storage.image.ImageSettingProcessor` | 0 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.common.support.network.protocol.storage.image.ImageSettingProcessor |
| extensions | `com.chua.image.support.filter.AbstractImageFilter` | 15 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.image.support.filter.AbstractImageFilter |
| extensions | `com.chua.image.support.filter.AbstractImagePointFilter` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.image.support.filter.AbstractImagePointFilter |
| extensions | `com.chua.image.support.filter.ImageGaussianBlurFilter` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/extensions/com.chua.image.support.filter.ImageGaussianBlurFilter |
| services | `com.chua.common.support.file.converter.ConvertFileSystem` | 2 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/services/com.chua.common.support.file.converter.ConvertFileSystem |
| services | `javax.imageio.spi.ImageReaderSpi` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/services/javax.imageio.spi.ImageReaderSpi |
| services | `javax.imageio.spi.ImageWriterSpi` | 1 | utils-support-filesystem-parent/utils-support-image-starter/src/main/resources/META-INF/services/javax.imageio.spi.ImageWriterSpi |

## 4. 使用方式

1. 在消费方 `pom.xml` 引入本模块（部署壳或业务模块，按 R7 归属判断）。
2. 需要开关的能力，按 `docs/configuration.md` 在 `application.yml` 配置 `plugin.*`；无配置项时按默认行为装配。
3. 扩展点：实现 `docs/annotations.md` 列出的 SPI 接口并在 `META-INF/extensions/<接口FQN>` 登记，或按注解约定（`@Spi` / `@Job` / `@AsyncTaskHandler` 等）标注实现。
4. 装配后按上方「入口」处的控制器 / 启动类 / SPI 索引验证；`docs/beans.md` 列出所有 `@Bean`，便于排查条件装配。
