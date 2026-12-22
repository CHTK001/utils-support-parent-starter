模块：utils-support-javacv-parent｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-javacv-parent｜构建：pom.xml｜最后更新：2026-12-22

## 1. 模块说明

- 一句话定位：JavaCV / JavaCPP 原生绑定能力族的分组父模块（`packaging=pom`），只做聚合构建与能力归组，不含实现代码。
- 依赖方向：上游 `utils-support-parent-starter`（根 POM，版本与 bytedeco 版本单源的唯一位置）；下游为组内叶子模块 `utils-support-javacv-ffmpeg-starter`。本父模块不依赖任何业务 starter。
- 边界：归本模块的判据是「能力来自 `org.bytedeco` 全家桶（javacv / javacpp / ffmpeg-platform / opencv-platform 等）原生绑定」；jaffree + 系统 ffmpeg 进程、Rust native 编解码这类不依赖 JavaCPP 的 FFmpeg 实现不归本组（见 `规则.md` R1/R4）。
- 装配入口：无（纯聚合 POM，无 `AutoConfiguration.imports`、无 Controller、无 SPI 索引；SPI 索引在各叶子模块的 `META-INF/extensions`）。
- 协作契约：本父模块不提供也不消费 SPI；跨模块协作全部在叶子模块内完成。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 组内聚合：`utils-support-javacv-starter` / `utils-support-javacv-ffmpeg-starter` 登记进 `<modules>` | 支持 | `utils-support-javacv-parent/pom.xml` 的 `<modules>`；根 POM `<modules>` 已登记本父模块 |
| bytedeco 版本单源（不在此处声明） | 支持 | 版本只在根 POM `<dependencyManagement>`：`${javacv.version}`=1.5.14、`${javacv.ffmpeg.version}`=7.1.1-1.5.12；本 POM 无任何 `<version>` |
| 原生能力族归组口径落地 | 支持 | 2026-12-22 `utils-support-ffmpeg-javacv-starter` 迁入并更名 `utils-support-javacv-ffmpeg-starter`；`mvn -o -q validate` EXIT=0 |
| JavaCPP 门户承载（Mat / Numpy / SystemOperations） | 支持 | 2026-12-23 新增 `utils-support-javacv-starter`，见其 `docs/MODULE.md` |

## 3. SPI 支持矩阵

本父模块自身无 SPI 提供与消费（依据：本目录除 `pom.xml`、`README.md`、`docs/MODULE.md` 外无源码目录、无 `META-INF/extensions`）。SPI 提供方见叶子模块 `utils-support-javacv-starter`（Mat / Numpy / SystemOperations 的 `javacpp` 实现）与 `utils-support-javacv-ffmpeg-starter` 的同名文档。

## 4. 任务：已完成

- ~~功能矩阵与 SPI 清单扫描~~（2026-12-22，证据：本目录无源码与 SPI 索引，`rg` 命中 0 处）
- ~~新增 JavaCV / JavaCPP 分组并迁入 `utils-support-javacv-ffmpeg-starter`~~（2026-12-22，证据：新建本父 POM 并登记根 `<modules>`；叶子模块目录迁入、`<parent>` 改为本模块、artifactId 更名；`mvn -o -q validate` EXIT=0、`-pl utils-support-javacv-parent/utils-support-javacv-ffmpeg-starter -am clean compile` EXIT=0；根 README 计数 241→242 / 分组 16→17、filesystem 父 README 与 `docs/MODULE.md`、`docs/capability-matrix.md`、common-starter 依赖图已同步）
- ~~新增 `utils-support-javacv-starter`（JavaCPP 门户承载）~~（2026-12-23，证据：`mvn -o clean compile -pl utils-support-javacv-parent/utils-support-javacv-starter -am` EXIT=0；行为探针 28/28 PASS；opencv 侧 `OpencvMatFactory` 15/15 PASS；根 README 计数 243→244）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- 无

## 7. 上下文说明（大任务后必更新）

- 2026-12-22 由用户明确要求新增本分组，覆盖了 `utils-support-parent-starter/AGENTS.md` 中「不新增细颗粒父模块」的旧约束；分组总数 16→17。
- 归组判据只认「能力来自 bytedeco 原生绑定」：`utils-support-ffmpeg-starter` 主链路是 jaffree + 系统 ffmpeg 命令，只用 `javacv` 的 `Frame` 类型，因此留在 filesystem；`utils-support-ffmpeg-rust-starter` 与 JavaCPP 无关，同样留在 filesystem。
- 本次迁移 **artifactId 变更**（`utils-support-ffmpeg-javacv-starter` → `utils-support-javacv-ffmpeg-starter`），与通常「搬家只改目录、GAV 不变」不同，外部消费方必须同步坐标；Java 包名 `com.chua.ffmpeg.support.*` / `com.chua.common.support.media.capture` 未变。
- bytedeco 全家桶必须同号（javacpp 无独立版本号，恒与 javacv 同号；`ffmpeg-platform` 的 `-1.5.12` 后缀表示针对 javacpp 1.5.12 编译），错配只在运行期抛 `NoSuchMethodError`；改版本只能改根 POM。
