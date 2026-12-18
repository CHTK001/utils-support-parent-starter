# utils-support-zip4j-starter

带密码 ZIP 解压：`Extractor` SPI 的 `zip` 实现（与 common 的 JDK 实现**同名覆盖**，order 100 压过 order 0），支持 ZipCrypto / WinZip AES。普通 ZIP 不需要它——`utils-support-common-starter` 的 `ZipExtractor` 用 JDK `java.util.zip` 就能解；本模块只补 JDK 做不到的**加密 ZIP**。

版本 `4.0.0.51`，JDK 25。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-zip4j-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 入口

解压统一走门户 `ExtractorFactory`，不需要 `new` 实现类：

```java
// 引入本模块后，.zip 由本实现处理（同名 zip、order 100 覆盖 common 的 JDK 实现）
File dir = ExtractorFactory.extract(new File("pkg.zip"), new File("/tmp/out"), true, "pkg.zip");
```

带口令时按同一个 SPI 名 `zip` 取实例，再调用扩展方法（`Extractor` 契约只定义两参 `extract`，口令是本实现的扩展）：

```java
Extractor extractor = ServiceProvider.of(Extractor.class).getExtension("zip");
if (extractor instanceof Zip4jExtractor zip4j) {
    zip4j.extract(new File("pkg.zip"), new File("/tmp/out"), "pwd123");
}
```

## SPI 登记

| 接口 | 别名 | 实现类 |
|---|---|---|
| `com.chua.common.support.network.download.extractor.Extractor` | `zip` | `com.chua.zip4j.support.extractor.Zip4jExtractor` |

- 索引文件：`META-INF/extensions/com.chua.common.support.network.download.extractor.Extractor`（与 common 的同名索引合并）。
- **同名覆盖**：common 也登记 `zip=...ZipExtractor`（`@Spi(order = 0)`），本模块登记 `zip=...Zip4jExtractor`（`@Spi(order = 100)`）。`ServiceProvider` 在同一别名下按 order 降序取第一个，因此引入本模块后 `getExtension("zip")` 与 `ExtractorFactory` 都命中本实现；未引入时回落 JDK 实现，调用方代码不变。
- 覆盖是**有意的**：加密 ZIP 只有本实现能解，JDK 实现作为「不引任何三方库」的兜底；不额外造 `zip4j` 这类第二别名，避免调用方要判断「用的是哪个名字」。

## 能力边界

- 支持：普通 ZIP、加密 ZIP（ZipCrypto / WinZip AES），目录条目与嵌套路径；解压前做 Zip Slip 路径逃逸校验与 5000 条上限（防压缩炸弹），越界/超限整体拒绝，不留半解压结果。
- 不支持：ZIP 打包与加密写入（归 `utils-support-filesystem-starter` 的 `Zip4jFileSystem`）；7z / rar（本仓无对应 `Extractor` 实现）；tar / tar.gz / gz（归 common 的 `TarExtractor` / `TarGzExtractor` / `GZipExtractor`）。
- 加密包未给口令时 `extract` 返回 `false` 并记日志，不会写出一半文件。

## 依赖

| 坐标 | 来源 | 用途 |
|---|---|---|
| `com.chua:utils-support-common-starter` | 本模块 `pom.xml` 直接声明 | `Extractor` 契约、`ExtractorFactory` 门户 |
| `net.lingala.zip4j:zip4j` | 本模块 `pom.xml` 直接声明，版本由根 POM `dependencyManagement` 单源管理（2.11.6） | 带密码 ZIP 解压 |

返回 [filesystem 父模块](../README.md)。
