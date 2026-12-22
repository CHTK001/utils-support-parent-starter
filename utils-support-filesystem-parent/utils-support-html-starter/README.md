# utils-support-html-starter

通过 `FileConvertSystem` SPI 将 HTML、Markdown、SVG、MHTML 与 EPUB 正文转为 UTF-8 HTML。解析使用 jsoup、commonmark 与 JDK，不需要商业 HTML 引擎、许可证、浏览器或外部程序。

版本：`4.0.0.51`｜JDK：`25`｜包名：`com.chua.html.support`

## 1. 安装与入口

```xml
<!-- HTML 文档转换，由 FileConvertSystem SPI 自动发现 -->
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-html-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

已继承本仓版本管理的消费方省略 `version`。本模块不注册 Spring Bean，不读取环境变量或配置文件。

推荐使用 common 模块的 `ConvertSupport` 门面：

```java
import com.chua.common.support.file.converter.ConvertSupport;

ConvertSupport.convert("epub", "html")
        .from("input.epub")
        .to("output.html")
        .convert();
```

流式来源需要显式提供实际格式；转换过程会在内存中读取输入，非增量转换：

```java
import com.chua.common.support.file.converter.ConvertSupport;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

var input = new ByteArrayInputStream("# 文档标题\n\n正文".getBytes(StandardCharsets.UTF_8));
var output = new ByteArrayOutputStream();
ConvertSupport.convert("md", "html")
        .from(input, "md")
        .to(output, "html")
        .convert();
String html = output.toString(StandardCharsets.UTF_8);
```

转换器关闭传入的输入流与输出流。文件路径不会被当成临时文件删除，输出父目录不存在时自动创建，同名目标会覆盖。

## 2. 格式与边界

| 输入 | 转换方式 | 边界 |
| --- | --- | --- |
| `html` / `htm` / `xhtml` | jsoup 解析并补齐 HTML 文档骨架 | 不执行脚本，不保留输入的字节排版 |
| `svg` | 保留内联 SVG 元素并包入 HTML | 不栅格化、不生成图片 |
| `md` | commonmark 渲染后补齐 HTML 骨架 | 输入按 UTF-8，未启用 GFM 表格等扩展 |
| `mhtml` / `mht` | 读取首个 `text/html` MIME 分段，支持 base64、quoted-printable 与原始正文 | 仅提取正文，不打包图片/CSS，不重写 `cid:` 资源 |
| `epub` | 读取 `container.xml` → OPF manifest/spine，按阅读顺序合并章节 body | 不合并 head 样式、字体、图片或章节链接，不提供电子书排版引擎 |

源/目标格式判断忽略大小写，目标只接受 `html`。PDF、Word、Excel 与 HTML 反向导出不属于本模块；相应转换由 filesystem 家族的其它模块提供。

EPUB 没有有效 OPF/spine 时按归档内 `.html/.htm/.xhtml` 文件名排序合并；spine 指向缺失章节、没有 HTML 正文或单个文本条目超过 8 MiB 时失败，不输出截断结果。非文本资源不保存到章节表，但输入压缩包与所有选中文本仍在内存中，不能把单条目上限理解为总内存上限。

HTML 输入使用自身 BOM/meta 字符集信息解析，缺失时由 jsoup 默认处理；Markdown 与 EPUB 文本按 UTF-8。MHTML 正文按传输编码解码后交给 HTML 解析器识别 BOM/meta，不额外使用 MIME charset 参数。

## 3. SPI 发现与直接调用

```java
import com.chua.common.support.file.converter.ConvertSetting;
import com.chua.common.support.file.converter.FileConvertSystem;
import com.chua.common.support.file.converter.FileSource;
import com.chua.common.support.spi.ServiceProvider;

var provider = ServiceProvider.of(FileConvertSystem.class);
var names = provider.getExtensions(); // 包含 HTML；目录中的名字规范化为大写
FileConvertSystem converter = provider.getExtension("html");
if (converter == null) {
    throw new IllegalStateException("HTML 转换模块未装配");
}
if (converter.isSupported("epub", "html")) {
    converter.convert(FileSource.of("input.epub"),
            FileSource.of("output.html"), new ConvertSetting());
}
```

唯一注册名为 `html`，不保留旧的商业引擎别名。实现类标注 `@Spi("html")`，索引位于：

```text
META-INF/extensions/com.chua.common.support.file.converter.FileConvertSystem
```

索引内容：

```text
html=com.chua.html.support.HtmlConvertFileSystem
```

`ConvertSupport` 遍历已注册实现，选择首个 `isSupported` 命中的转换器。同时装配多个支持同一格式的实现时，需要固定本实现的调用方应按上述名字取用。

`FileConvertSystemFlow` 消费的是另一个 `ConvertFileSystem` SPI（名字形如 `epub2html`），本模块未登记该契约；调用本模块请使用 `ConvertSupport` 或 `FileConvertSystem`。

## 4. API 语义

| 方法 | 行为 |
| --- | --- |
| `isSupported(sourceType, targetType)` | 源为上述八种扩展名且目标为 HTML 时返回 true，null 源返回 false |
| `convert(source, target, setting)` | 接受本地路径或输入流，写文件或输出流；失败包装为 `RuntimeException("文件转HTML转换失败", cause)` |

路径输入从文件后缀推断格式，输入流读取 `FileSource.type`。`FileSource` 契约虽然也有 URL 来源，本实现只读取路径或输入流；URL 来源会失败。`ConvertSetting` 用于满足公共契约，本实现未消费其中的 `charset/overwrite/startRow/limit` 字段。

输出前继续调用 `HtmlWatermarkRemover` 的历史评估版文本清理，兼容已有转换流程。它不是通用清洗器，关键字覆盖 `Evaluation Only`、`Created with Aspose`、`Aspose`、`Trial Version`、`Watermark`、`Demo`、`Evaluation`；可能删除包含这些词的标签或整行，业务文档含同名正常内容时须评估这一既有行为。

独立清理入口：

```java
import com.chua.html.support.HtmlWatermarkRemover;

String cleaned = HtmlWatermarkRemover.removeWatermark("<p>正文</p>");
```

HTML 归一化与上述关键字清理不提供脚本安全净化；展示不可信内容时由调用方选择安全策略。

## 5. 依赖来源

| 依赖 | 引入位置 | 用途 |
| --- | --- | --- |
| `com.chua:utils-support-common-starter` | 本模块 POM 直接 compile 声明 | 转换契约、文件来源与 SPI |
| `org.jsoup:jsoup` | 本模块 POM 直接 compile 声明 | HTML/XML 解析与输出 |
| `org.commonmark:commonmark` | 本模块 POM 直接 compile 声明 | Markdown 解析和渲染 |
| `org.junit.jupiter:junit-jupiter` | 本模块 POM 直接 test 声明 | 门户测试 |
| `org.projectlombok:lombok` / `com.google.code.findbugs:jsr305` | 根 POM dependencies 继承 | 编译期注解 |
| `org.slf4j:slf4j-api` | common 传递引入 | 日志接口 |

第三方与内部版本由根 POM 的 dependencyManagement/BOM 统一托管；版本管理本身不引入依赖。模块没有独立 Maven 仓库声明。`com.luhuiguo:aspose-*` 与 `com.aspose:aspose-pub` 属其它模块，不随本次 HTML 引擎替换删除。

## 6. 构建与验证

仓库根目录运行：

```bash
mvn -o -pl utils-support-filesystem-parent/utils-support-html-starter -am clean compile -DskipTests
mvn -o -pl utils-support-filesystem-parent/utils-support-html-starter test -Dmaven.test.skip=false -DskipTests=false
```

门户测试 `FileConvertSystemTest` 经 SPI/ConvertSupport 覆盖格式目录、正文转换、EPUB 顺序和失败语义，不实例化内部实现。全仓从零构建不执行测试，不能替代此处格式验证。

模块保留了 `native-image` 反射与 SPI 资源配置；GraalVM 原生镜像构建未实测，不能据配置存在认定已兼容。

## 7. 文档导航

- [模块上下文与功能矩阵](docs/MODULE.md)
- [架构与使用流程](docs/architecture.md)
- [依赖关系](docs/dependencies.md)
- [注解说明](docs/annotations.md)
- [配置项](docs/configuration.md)
- [Bean 清单](docs/beans.md)
