模块：utils-support-javacv-ffmpeg-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-javacv-parent/utils-support-javacv-ffmpeg-starter｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：基于 JavaCV / JavaCPP 的 FFmpeg 原生编解码实现（`utils-support-javacv-ffmpeg-starter`，位于 `utils-support-javacv-parent`）。
- 上游依赖：`utils-support-ffmpeg-starter`（`FFmpegProcessor` / `ScreenCature` 等契约与 jaffree 命令行实现）、`utils-support-common-starter`（SPI 与通用工具）；第三方 `org.bytedeco:javacv` + `org.bytedeco:ffmpeg-platform`。
- 边界：只提供 JavaCV/JavaCPP 侧的音视频实现，不持有 Spread 视频业务（`规则.md` R1/R2）；jaffree 命令行链路归 `utils-support-ffmpeg-starter`，Rust native 实现归 `utils-support-ffmpeg-rust-starter`。
- 装配入口：SPI 索引 `META-INF/extensions` 提供 4 个接口、4 个实现登记。
- 协作契约：提供 SPI —— `com.chua.common.support.codec.video.VideoDecoder`、`com.chua.common.support.codec.video.VideoEncoder`、`com.chua.common.support.media.codec.ScreenCature`、`com.chua.common.support.media.ffmpeg.FFmpegProcessor`；消费 SPI —— 无（`ServiceProvider.of` 调用 0 处）。
- 2026-12-22 更名：由 `utils-support-ffmpeg-javacv-starter` 迁入 `utils-support-javacv-parent` 并更名 `utils-support-javacv-ffmpeg-starter`；**artifactId 变更，Java 包名不变**，外部消费方需同步坐标。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现：com.chua.common.support.codec.video.VideoDecoder（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.codec.video.VideoDecoder 索引登记；实现明细见 §3 |
| SPI 实现：com.chua.common.support.codec.video.VideoEncoder（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.codec.video.VideoEncoder 索引登记；实现明细见 §3 |
| SPI 实现：com.chua.common.support.media.codec.ScreenCature（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.media.codec.ScreenCature 索引登记；实现明细见 §3 |
| SPI 实现：com.chua.common.support.media.ffmpeg.FFmpegProcessor（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.media.ffmpeg.FFmpegProcessor 索引登记；实现明细见 §3 |
| NVENC 硬编 `h264_nvenc` | 未实测 | 需 NVIDIA GPU 与 ffmpeg-platform 原生库；本机未实测 |
| CUVID 硬解 `h264_cuvid` | 未实测 | 同上，需 CUDA 环境 |
| JavaCV 屏幕采集（gdigrab / javacv） | 未实测 | 需真实桌面会话，未在 CI/无头环境实测 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.codec.video.VideoDecoder | h264_cuvid | com.chua.ffmpeg.support.codec.H264NvencVideoDecoder | utils-support-javacv-ffmpeg-starter | 支持 | META-INF/extensions/com.chua.common.support.codec.video.VideoDecoder 索引登记；本模块源码含实现类 |
| com.chua.common.support.codec.video.VideoEncoder | h264_nvenc | com.chua.ffmpeg.support.codec.H264NvencVideoEncoder | utils-support-javacv-ffmpeg-starter | 支持 | META-INF/extensions/com.chua.common.support.codec.video.VideoEncoder 索引登记；本模块源码含实现类 |
| com.chua.common.support.media.codec.ScreenCature | javacv | com.chua.common.support.media.capture.JavaCVScreenCapture | utils-support-javacv-ffmpeg-starter | 支持 | META-INF/extensions/com.chua.common.support.media.codec.ScreenCature 索引登记；本模块源码含实现类 |
| com.chua.common.support.media.ffmpeg.FFmpegProcessor | javacv | com.chua.ffmpeg.support.processor.javacv.JavaCVFFmpegProcessor | utils-support-javacv-ffmpeg-starter | 支持 | META-INF/extensions/com.chua.common.support.media.ffmpeg.FFmpegProcessor 索引登记；本模块源码含实现类 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 清单扫描~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/构造，`temp/module-fill-report.txt`，`gen-module-docs -Verify`）
- ~~迁入 JavaCV 能力族并更名 `utils-support-javacv-ffmpeg-starter`~~（2026-12-22，证据：目录迁至 `utils-support-javacv-parent/`，叶子 POM `<parent>` 改为 `utils-support-javacv-parent`、`<artifactId>` 更名；`mvn -o -q validate` EXIT=0、`mvn -o -q -pl utils-support-javacv-parent/utils-support-javacv-ffmpeg-starter -am clean compile` EXIT=0；产物 `target/classes/META-INF/extensions` 4 条索引齐全）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- NVENC/CUVID 与 JavaCV 屏幕采集的真实设备实测（前置：NVIDIA GPU / 桌面会话），当前矩阵标「未实测」。

## 7. 上下文说明（大任务后必更新）

- 2026-12-22 起本模块属于 `utils-support-javacv-parent`（JavaCV/JavaCPP 能力族），不是 filesystem 组。查路径时不要再按 `utils-support-filesystem-parent/...` 找。
- 只有本模块真正依赖 bytedeco 原生绑定（`javacv` + `ffmpeg-platform`）；`utils-support-ffmpeg-starter` 只用 `javacv` 的 `Frame` 类型做屏幕采集，主链路是 jaffree 调系统 ffmpeg；`utils-support-ffmpeg-rust-starter` 与 JavaCPP 无关。
- 版本单源在根 POM：`${javacv.version}` = `1.5.14`（javacv / javacpp / javacpp-platform 同号）、`${javacv.ffmpeg.version}` = `7.1.1-1.5.12`。bytedeco 全家桶必须同号，错配只在运行期抛 `NoSuchMethodError`。
- 取实现只走 `ServiceProvider.of(...).getExtension("h264_nvenc" / "h264_cuvid" / "javacv")`，不 new 实现类。
