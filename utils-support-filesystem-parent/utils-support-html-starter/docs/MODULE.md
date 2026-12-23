模块：utils-support-html-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-filesystem-parent/utils-support-html-starter｜构建：pom.xml｜最后更新：2026-12-23

## 1. 模块说明

- 一句话定位：通过 FileConvertSystem 契约把 HTML、Markdown、SVG、MHTML 和 EPUB 正文转换为 UTF-8 HTML。
- 依赖方向：依赖 common 的转换契约、jsoup 与 commonmark；不依赖 Spring、数据库或上层业务模块。同仓无直接消费模块。
- 边界：只做文档内容转换，不提供浏览器排版、PDF/图片导出、外部资源打包或通用 DOM 服务。
- 装配入口：SPI 索引 META-INF/extensions 提供 1 个接口、1 条实现登记
- 协作契约：提供 SPI：com.chua.common.support.file.converter.FileConvertSystem；消费 SPI：无（ServiceProvider.of 命中 0 处）
- 协作契约（与相邻模块）：调用方使用 common 的 ConvertSupport 或 ServiceProvider；输出前沿用 HtmlWatermarkRemover 的历史清理规则。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| SPI 实现组 com.chua.common.support.file.converter.FileConvertSystem（1 个实现） | 支持 | META-INF/extensions/com.chua.common.support.file.converter.FileConvertSystem 索引（实现明细见 §3） |
| HTML/HTM/XHTML 骨架、SVG 元素、Markdown 中文与强调 | 支持 | FileConvertSystemTest：17/17 门户测试（2026-12-23），均通过 ConvertSupport/SPI |
| MHTML/MHT 正文提取、base64/QP、折行头 | 支持 | FileConvertSystemTest#mhtmlDecodesBase64WithFoldedMixedCaseHeaders、mhtDecodesQuotedPrintableSoftLineBreaks |
| EPUB spine 顺序、相对路径、无 OPF 按名回退 | 支持 | FileConvertSystemTest 的三项 EPUB 成功用例 |
| EPUB 缺章/无章/文本条目超 8 MiB 拒绝且无输出 | 支持 | FileConvertSystemTest 的三项 EPUB 失败用例 |
| 本地文件与流、创建目标父目录、源文件不变 | 支持 | FileConvertSystemTest#fileConversionPreservesSourceAndCreatesTargetParent |
| 浏览器排版、图片/PDF 导出、资源打包 | 不支持 | 本模块仅解析/合并 HTML 正文，设计不包含渲染器与资源打包 |
| GraalVM 原生镜像 | 未实测 | 仅保留 META-INF/native-image 配置，本轮未运行 native-image |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.file.converter.FileConvertSystem | html | com.chua.html.support.HtmlConvertFileSystem | utils-support-html-starter | 支持 | 索引 + @Spi("html")；FileConvertSystemTest#spiDiscoveryExposesHtmlConverter 实测枚举 HTML、按 html 取用 |

## 4. 任务：已完成

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）
- ~~商业 HTML 引擎替换为 JDK + jsoup/commonmark，修正 MIME/EPUB 边界并同步文档~~（2026-12-23，证据：clean compile BUILD SUCCESS；FileConvertSystemTest 17/17，0 失败/跳过；详细日志与容器复验见《Maven容器从零构建三仓》）
- ~~容器 f3 空 Maven 仓、重新 clone 三仓并顺序 clean install~~（2026-12-23，证据：《Maven容器从零构建三仓》f3 日志：utils 244/244、spring 59/59、api 32/32，三仓 BUILD SUCCESS / EXIT=0 / ERROR=0；HTML 旧制品 0，两项替代依赖均从 alimaven 下载）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- GraalVM 原生镜像构建未实测，当前只有元数据配置。

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：HtmlConvertFileSystem
- 当前有效口径：SPI 别名为 html（枚举为 HTML），不保留旧别名；直接依赖 common、jsoup、commonmark，JUnit 仅测试使用，版本在根 POM 托管。
- 易踩坑：ConvertSupport 使用 FileConvertSystem，FileConvertSystemFlow 使用另一个 ConvertFileSystem 契约，后者不能发现本模块。HTML 归一化不等于安全净化；历史水印清理可能删除含关键字的整行，调用方须了解此兼容语义。
- 最近一次大任务结论：2026-12-23 clean 编译通过、门户 17/17，提交 0132b8c51 的容器空仓 f3 三仓 335/335 全绿。SPI 仅 html，POM 不含商业 HTML 引擎或其专仓。MHTML 不嵌入资源；EPUB 仅合并 body，单文本条目超 8 MiB、无正文或缺 spine 章节报错，不伪造成功。原始日志在《Maven容器从零构建三仓》同名业务目录；整仓构建跳过测试，17 个格式测试另在本地真实执行。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
