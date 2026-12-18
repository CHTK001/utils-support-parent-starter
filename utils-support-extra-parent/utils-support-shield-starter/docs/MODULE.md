模块：utils-support-shield-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-shield-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：可执行 jar 保护模块（逐类 AES-256-GCM、资源加密、字符串/指令改写、Ed25519 离线机器绑定、`java -jar` 透明启动引导）。
- 依赖方向：上游 `utils-support-common-starter`（ServiceProvider SPI 门户，仅打包期使用）、`org.ow2.asm:asm`（字节码改写）；下游无（独立命令行/打包入口，不被其他模块依赖）。
- 边界：归属本模块的是「打包期归档展平、逐条目加密、许可证签发与校验、运行时解密类加载」；不归属的是业务模块的授权平台/分发/原生 exe 封装（仅提供 jar 级保护能力）。运行时明文类只包含 `com.chua.shield.support.{runtime,crypto,format,license,machine}` 与 `ShieldException`，不携带 SPI/打包期类。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.shield.support.spi.ShieldArchiveHandler`、`META-INF/extensions/com.chua.shield.support.spi.ShieldFileProcessor`；CLI 入口 `com.chua.shield.support.cli.ShieldTool`。
- 协作契约：提供 SPI `ShieldArchiveHandler`（`jar` / `spring-boot`）、`ShieldFileProcessor`（`java`/`yaml`/`properties`/`json`/`xml`/`html`/`text`/`jar`/`default`）；消费 `ServiceProvider` 发现机制。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 普通可执行 jar 保护（逐类 AES-256-GCM + 资源加密 + 引导启动） | 支持 | `JarShieldPackagerTest#protectedJarRunsAndHidesPlaintext`（真实 `java -jar`） |
| Spring Boot fat jar 保护（展平 BOOT-INF/classes 与 BOOT-INF/lib 嵌套 jar） | 支持 | `JarShieldPackagerTest#springBootFatJarIsFlattenedAndProtected`（真实 `java -jar`） |
| 字符串常量加密（LDC → 密文 + `ShieldStrings.reveal`） | 支持 | `JarShieldPackagerTest#protectedJarRunsAndHidesPlaintext`（jar 字节无明文、运行输出正确） |
| 方法入口空指令填充 | 支持 | `ClassShieldTransformer` + `JarShieldPackagerTest#protectedJarRunsAndHidesPlaintext` |
| 一机一包（Ed25519 许可证 + 机器指纹标签 + 主密钥信封） | 支持 | `JarShieldPackagerTest#otherMachineIsRejected`、`#portableJarRunsAnywhere` |
| 许可证/载荷/密文篡改拒绝 | 支持 | `JarShieldPackagerTest#tamperedLicenseIsRejected`、`AesGcmTest#aadMismatchIsRejected`、`#tamperedCiphertextIsRejected` |
| 许可证有效期（`--days N`） | 支持 | `LicenseCodecTest#expiryIsHonoured` |
| 资源按文件处理器加密（yaml/properties/json/xml/html/text/jar） | 支持 | `ShieldSpiTest#fileProcessorsAreDiscoveredAndRoutedBySuffix`、`#sensitiveProcessorsEncryptWhileDefaultDoesNot` |
| 多版本（multi-release）jar | 不支持 | `JarArchiveHandler` / `SpringBootArchiveHandler` 直接抛 `ShieldException`（原因：类加载器不按版本目录解密） |
| 原生进程持有密钥 / VMP 虚拟化 / 完整控制流混淆 | 不支持 | 未实现（设计边界：仅字符串常量与入口填充改写，栈帧不变） |
| Spring Boot fat jar 嵌套 `META-INF/services` 合并 | 不支持 | `SpringBootArchiveHandler#skipNested` 跳过（展平后由宿主自行合并） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.shield.support.spi.ShieldArchiveHandler | jar | com.chua.shield.support.spi.archive.JarArchiveHandler | utils-support-shield-starter | 支持 | `META-INF/extensions/com.chua.shield.support.spi.ShieldArchiveHandler` 索引 + `ShieldSpiTest#archiveHandlersAreDiscoveredThroughServiceProvider` |
| com.chua.shield.support.spi.ShieldArchiveHandler | spring-boot | com.chua.shield.support.spi.archive.SpringBootArchiveHandler | utils-support-shield-starter | 支持 | 同上；`JarShieldPackagerTest#springBootFatJarIsFlattenedAndProtected` |
| com.chua.shield.support.spi.ShieldFileProcessor | java | com.chua.shield.support.spi.file.JavaFileProcessor | utils-support-shield-starter | 支持 | `META-INF/extensions/com.chua.shield.support.spi.ShieldFileProcessor` 索引 + `ShieldSpiTest` |
| com.chua.shield.support.spi.ShieldFileProcessor | yaml | com.chua.shield.support.spi.file.YamlFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | properties | com.chua.shield.support.spi.file.PropertiesFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | json | com.chua.shield.support.spi.file.JsonFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | xml | com.chua.shield.support.spi.file.XmlFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | html | com.chua.shield.support.spi.file.HtmlFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | text | com.chua.shield.support.spi.file.TextFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | jar | com.chua.shield.support.spi.file.JarFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldFileProcessor | default | com.chua.shield.support.spi.file.DefaultFileProcessor | utils-support-shield-starter | 支持 | 同上 |
| com.chua.common.support.spi.ServiceProvider | - | -（消费） | utils-support-common-starter | 支持 | `ShieldProcessors` 调用 `ServiceProvider.of(...).list()` |

## 4. 任务：已完成

- ~~新增可执行 jar 保护模块（逐类加密/资源加密/字符串加密/机器绑定/启动引导）~~（2026-12-18，证据：`mvn -o test` 30/30 通过，含真实 `java -jar` 启动、换机拒绝、篡改拒绝）
- ~~SPI 化归档处理器与文件处理器（jar/spring-boot + java/yaml/properties/json/xml/html/text/jar/default）~~（2026-12-18，证据：`ShieldSpiTest` 3/3、`JarShieldPackagerTest#springBootFatJarIsFlattenedAndProtected`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 控制流混淆（不透明谓词/跳转打乱）需要重算 StackMapTable 并解析全部父类，未实现
- 原生进程持有密钥（JNI/native）与 VMP 虚拟化未实现
- Spring Boot 展平后嵌套 jar 的 `META-INF/services` 未合并

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`JarShieldPackager`（打包主流程）、`ShieldBootstrap`（运行时入口）、`ShieldGuard`（许可证/指纹校验 + 主密钥）、`ShieldClassLoader`（按需解密）、`ClassShieldTransformer`（ASM 改写）、`ShieldProcessors`（SPI 门户）、`ShieldTool`（CLI）。
- 当前有效口径：条目密钥 = `HMAC-SHA256(master, "chua-shield/entry/v1|" + binding + "|" + label)`，打包与加载两端必须走同一派生（曾因打包直接用 master 导致 `AEADBadTagException`，已修）；`ShieldFormat.classEntry/resourceEntry` 用条目名的 SHA-256 做文件名；`META-INF/**` 与 `META-INF/versions/**` 不加密（后者直接拒绝）。
- 易踩坑：`ServiceProvider#list()` 返回的键是**大写**（如 `JAVA`、`YAML`、`DEFAULT`），按名取实现不能按小写 key 查；`ZipFile` 没有 `getManifest()`，打包读取清单必须用 `JarFile`；`ShieldClassLoader#getResource` 对加密资源返回 null，只能走 `getResourceAsStream`。
- 最近一次大任务结论：2026-12-18 完成 SPI 化（归档处理器 + 文件处理器）与 Spring Boot fat jar 展平支持，30/30 测试通过。
