# utils-support-javacv-parent

JavaCV / JavaCPP 原生绑定能力族的分组父模块。`packaging` 为 `pom`，只做聚合构建与能力归组，不含实现代码。版本 `4.0.0.51`，JDK 25。

## 归组口径

放这里的唯一标准：**模块的能力来自 `org.bytedeco` 全家桶（javacv / javacpp / ffmpeg-platform / opencv-platform 等）的原生绑定**。jaffree、系统 `ffmpeg` 进程、Rust native 这类不依赖 JavaCPP 的 FFmpeg 实现仍留在 [filesystem](../utils-support-filesystem-parent/README.md)。

`javacpp` 侧没有独立版本号，恒与 `javacv` 同号；`ffmpeg-platform` 的版本末尾 `1.5.12` 表示该组原生绑定针对 javacpp 1.5.12 编译。全组版本由根 POM `dependencyManagement` 单源管理（`${javacv.version}` = `1.5.14`、`${javacv.ffmpeg.version}` = `7.1.1-1.5.12`），本父模块不声明任何版本。

## 模块目录

| 模块 README | 主要能力 |
|---|---|
| [javacv-ffmpeg](utils-support-javacv-ffmpeg-starter/README.md) | 基于 JavaCV/JavaCPP 的 FFmpeg 原生编解码：`h264_nvenc` / `h264_cuvid` 视频编解码、JavaCV 屏幕采集、`javacv` 处理器 SPI |

## 安装与使用

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-javacv-ffmpeg-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

引入即携带 `javacv` + `ffmpeg-platform`（含各平台 FFmpeg 原生库与 JavaCPP 运行时）。若宿主已引入其他 bytedeco 组件，需确认 `javacpp` 版本仲裁后仍 ≥ 1.5.14，否则原生加载可能失败。

调用走 SPI，不直接 `new` 实现类：

```java
// 视频编码器：h264_nvenc
VideoEncoder encoder = ServiceProvider.of(VideoEncoder.class).getExtension("h264_nvenc");
// 屏幕采集：javacv
ScreenCature capture = ServiceProvider.of(ScreenCature.class).getExtension("javacv");
```

## 构建

```bash
mvn -o -q -pl utils-support-javacv-parent/utils-support-javacv-ffmpeg-starter -am clean compile
```

## 迁移记录

- 2026-12-22：由 `utils-support-filesystem-parent/utils-support-ffmpeg-javacv-starter` 迁入本组，并更名为 `utils-support-javacv-ffmpeg-starter`。**artifactId 已变更**，外部消费方需同步坐标；Java 包名未变。
- `utils-support-ffmpeg-starter`、`utils-support-ffmpeg-rust-starter` 仍留在 filesystem 组：前者只用 `javacv` 的 `Frame` 类型（jaffree 是主链路），后者不依赖 JavaCPP。
