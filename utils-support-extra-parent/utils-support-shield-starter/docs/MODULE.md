模块：utils-support-shield-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-shield-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

- 一句话定位：可执行 jar 保护模块（逐类 AES-256-GCM、资源加密、字符串加密、重命名、控制流混淆、调试剥离、VMP 虚拟化、Ed25519 离线机器绑定、原生进程持钥、`java -jar` 透明启动引导）。
- 依赖方向：上游 `utils-support-common-starter`（ServiceProvider SPI 门户，仅打包期使用）、`org.ow2.asm:asm/asm-tree/asm-commons`（字节码改写与 VMP 编译）；下游无（独立命令行/打包入口，不被其他模块依赖）。
- 边界：归属本模块的是「打包期归档展平、逐条目加密、字节码改写、VMP 编译与解释、许可证签发与校验、运行时解密类加载、原生密钥进程协议」；运行时不携带 ASM 与 common-starter，只携带 `com.chua.shield.support.{runtime,crypto,format,license,machine}` 与 `ShieldException` 纯 JDK 类。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.shield.support.spi.ShieldArchiveHandler`、`...ShieldFileProcessor`；链式入口 `ShieldProtector`；CLI `ShieldTool`。
- 协作契约：提供 SPI `ShieldArchiveHandler`（`jar` / `spring-boot`）、`ShieldFileProcessor`（`java`/`yaml`/`properties`/`json`/`xml`/`html`/`text`/`jar`/`default`）；运行时密钥提供者 `ShieldKeyProvider`（`java` / `native`）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 普通可执行 jar 保护（逐类加密 + 资源加密 + 引导启动） | 支持 | `JarShieldPackagerTest#protectedJarRunsAndHidesPlaintext` |
| 普通库 jar（无 Main-Class）保护 + 启动器模式（`java -jar shield.jar <主类>` / `ShieldLauncher`） | 支持 | `AdvancedProtectionTest#ordinaryLibraryJarRunsWithShieldLauncher` |
| Spring Boot 资源分离加密：thin 布局（app.jar + lib/*.jar 分离）保持 lib 独立并自动重写相对 Class-Path | 支持 | `SpringBootSeparatedResourcesTest#thinLayoutKeepsLibSeparatedAndRewritesClassPath` |
| Spring Boot 加密资源 URL/目录解析（getResource/getResources/getResourceAsStream，临时目录解密 + 关闭清理） | 支持 | `SpringBootSeparatedResourcesTest#encryptedSpringBootResourcesResolvableAsUrls` |
| Spring Boot fat jar 保护（展平 BOOT-INF/classes 与嵌套 jar、合并 META-INF/services） | 支持 | `JarShieldPackagerTest#springBootFatJarIsFlattenedAndProtected`、`AdvancedProtectionTest#springBootServicesAreMergedAcrossNestedJars` |
| WAR（WEB-INF/classes + WEB-INF/lib 展平，`--main` 指定入口） | 支持 | `FrameworkHandlersTest#warLayoutIsDetectedAndRunsWithMainClassOverride` |
| 解包目录输入（classes 目录 / 解包运行目录） | 支持 | `FrameworkHandlersTest#explodedDirectoryInputIsDetectedAndPacked` |
| Micronaut / Vert.x / Quarkus uber / OSGi 按文件内容自动切换处理器 | 支持 | `FrameworkHandlersTest#frameworkMarkersSwitchArchiveHandlerAndStillRun`、`ShieldSpiTest#archiveHandlersAreDiscoveredThroughServiceProvider` |
| Quarkus fast-jar 明确拒绝并提示改用 uber-jar | 支持 | `FrameworkHandlersTest#quarkusFastJarIsRejectedWithActionableMessage` |
| 文件处理器内容嗅探（无扩展名 class 魔数 CAFEBABE 自动切 java） | 支持 | `ShieldSpiTest#fileProcessorSwitchesByContentMagicBeforeSuffix` |
| 链式初始化（`ShieldProtector` withXxx / withDefaultHardening / withFullProtection） | 支持 | `AdvancedProtectionTest#chainedHardeningRenamesHidesAndRuns` |
| 字符串/数字常量加密 + static final ConstantValue 迁移（ShieldStrings / ShieldNumbers） | 支持 | `ClassShieldTransformerTest`、`ExtraObfuscationTest#constantFieldsNumbersAndPrivateMembersAreObfuscated` |
| private 成员名混淆（`--rename-members`：private 方法/字段重命名并同步调用点） | 支持 | `ExtraObfuscationTest#constantFieldsNumbersAndPrivateMembersAreObfuscated` |
| VMP 自动全量模式（`--vmp-all`：所有可编译方法转 .bin，不支持指令自动跳过） | 支持 | `AdvancedProtectionTest` 等 |
| 字符串常量加密 | 支持 | `ClassShieldTransformerTest`、`AdvancedProtectionTest#chainedHardeningRenamesHidesAndRuns` |
| 重命名混淆（非主类业务类改 `x/<base36>`，引用/描述符同步重映射） | 支持 | `AdvancedProtectionTest#chainedHardeningRenamesHidesAndRuns`（`renamedClasses=2`，真实运行通过） |
| 控制流混淆（不透明谓词 + 死分支） | 支持 | `ClassShieldTransformerTest`（检出 IFEQ 不透明跳转） |
| 调试信息剥离（SourceFile/行号/局部变量/方法参数） | 支持 | `ClassShieldTransformerTest` |
| 反调试/反 Attach（拒绝 Agent/JDWP/JMX 参数 + 自动 -XX:+DisableAttachMechanism 重启） | 支持 | `AntiDebugTest#antiDebugReexecsWithDisableAttachMechanism` |
| VMP 虚拟化（方法体→自定义指令流→ShieldVm 解释执行） | 支持 | `AdvancedProtectionTest#vmpVirtualizesMethodAndInterpretsCorrectly`（循环/分支/字段/方法调用，结果 32） |
| VMP 不支持指令 fail-closed（invokedynamic 等） | 支持 | `AdvancedProtectionTest#vmpRejectsUnsupportedInvokeDynamic` |
| 原生进程持有主密钥（`shield-keyholder.exe`，C/OpenSSL） | 支持 | `AdvancedProtectionTest#nativeKeyHolderRunsFromJarExtraction`（helper+DLL 随 jar 释放运行） |
| 原生 helper 缺失 fail-closed | 支持 | `AdvancedProtectionTest#nativeKeyHolderMissingFailsClosed` |
| 反编译验证（静态：jar 无业务 class / 密文 ASM 解析全失败 / 无明文串与原类名 / 清单白名单不含真实主类；运行时：类名重命名 x.N，native 模式 heap dump 无主密钥） | 支持 | `AntiDecompileVerificationTest#staticArtifactsCannotBeReadOrDecompiled` + heap dump 实测（java 模式主密钥命中 1 vs native 0，secret/orig class 命中 0） |
| JUnit 使用示例（`ShieldUsageExamplesTest` 9 个用例：指纹/链式加固/一机一包/库 jar 启动器/VMP/Spring Boot 资源/原生持钥/detect/篡改拒绝） | 支持 | `ShieldUsageExamplesTest` 9/9 |
| 独立可执行 CLI jar（`-cli.jar`，`java -jar ... fingerprint|pack|...` 直接运行，无需 -cp） | 支持 | `pom.xml` shade 配置 + `ShieldSpiTest#fallbackIndexDiscoveryWorksWithoutServiceProvider`；命令行实测 `fingerprint/spi/keygen/pack/inspect/detect` 全通过 |
| 获取当前电脑指纹（`ShieldProtector.currentMachineFingerprint()` / `MachineFingerprint.label()` / `MachineFingerprint.current()` / CLI `fingerprint`） | 支持 | `AdvancedProtectionTest#currentMachineFingerprintIsExposedAndBindable` |
| 一机一包（Ed25519 许可证 + 机器指纹标签 + 主密钥信封） | 支持 | `AdvancedProtectionTest#currentMachineFingerprintIsExposedAndBindable`、`JarShieldPackagerTest#otherMachineIsRejected` |
| 许可证/载荷/密文篡改拒绝 | 支持 | `JarShieldPackagerTest#tamperedLicenseIsRejected`、`AesGcmTest#aadMismatchIsRejected` |
| 许可证有效期（`--days N`） | 支持 | `LicenseCodecTest#expiryIsHonoured` |
| 资源按文件处理器加密（yaml/properties/json/xml/html/text/jar） | 支持 | `ShieldSpiTest`、`ShieldFileProcessor` 各实现 |
| 多版本（multi-release）jar | 不支持 | `JarArchiveHandler` / `SpringBootArchiveHandler` 抛 `ShieldException` |
| VMP 支持 invokedynamic / multianewarray / jsr / monitorenter | 不支持 | `VmMethodCompiler` 抛 `ShieldException` 指明方法 |
| 重命名后基于原类名字符串反射 | 不支持 | 需按项目选择是否开启 rename（README 已注明） |
| Spring Boot 展平后非 services 的 `META-INF/*` 合并 | 不支持 | 仅 `META-INF/services/*` 合并 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.shield.support.spi.ShieldArchiveHandler | jar | com.chua.shield.support.spi.archive.JarArchiveHandler | utils-support-shield-starter | 支持 | `META-INF/extensions/com.chua.shield.support.spi.ShieldArchiveHandler` + `ShieldSpiTest` |
| com.chua.shield.support.spi.ShieldArchiveHandler | spring-boot（order 200） | com.chua.shield.support.spi.archive.SpringBootArchiveHandler | utils-support-shield-starter | 支持 | 同上 + `AdvancedProtectionTest#springBootServicesAreMergedAcrossNestedJars` |
| com.chua.shield.support.spi.ShieldArchiveHandler | quarkus（order 190） | com.chua.shield.support.spi.archive.QuarkusArchiveHandler | utils-support-shield-starter | 支持 | 索引 + `FrameworkHandlersTest#frameworkMarkersSwitchArchiveHandlerAndStillRun` |
| com.chua.shield.support.spi.ShieldArchiveHandler | micronaut（order 180） | com.chua.shield.support.spi.archive.MicronautArchiveHandler | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldArchiveHandler | vertx（order 170） | com.chua.shield.support.spi.archive.VertxArchiveHandler | utils-support-shield-starter | 支持 | 同上 |
| com.chua.shield.support.spi.ShieldArchiveHandler | war（order 160） | com.chua.shield.support.spi.archive.WarArchiveHandler | utils-support-shield-starter | 支持 | `FrameworkHandlersTest#warLayoutIsDetectedAndRunsWithMainClassOverride` |
| com.chua.shield.support.spi.ShieldArchiveHandler | osgi（order 150） | com.chua.shield.support.spi.archive.OsgiArchiveHandler | utils-support-shield-starter | 支持 | `FrameworkHandlersTest#frameworkMarkersSwitchArchiveHandlerAndStillRun` |
| com.chua.shield.support.spi.ShieldArchiveHandler | directory（order 5） | com.chua.shield.support.spi.archive.DirectoryArchiveHandler | utils-support-shield-starter | 支持 | `FrameworkHandlersTest#explodedDirectoryInputIsDetectedAndPacked` |
| com.chua.shield.support.spi.ShieldFileProcessor | java | com.chua.shield.support.spi.file.JavaFileProcessor | utils-support-shield-starter | 支持 | `META-INF/extensions/com.chua.shield.support.spi.ShieldFileProcessor` + `ShieldSpiTest` |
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

- ~~新增可执行 jar 保护模块（逐类加密/资源加密/字符串加密/机器绑定/启动引导）~~（2026-12-18，证据：`mvn -o clean test` 60/60 通过）
- ~~SPI 化归档处理器与文件处理器（jar/spring-boot + java/yaml/properties/json/xml/html/text/jar/default）~~（2026-12-18，证据：`ShieldSpiTest` 3/3）
- ~~链式初始化 `ShieldProtector`（withXxx / withDefaultHardening / withFullProtection）~~（2026-12-18，证据：`chainedHardeningRenamesHidesAndRuns`）
- ~~反反编译加固：重命名混淆、不透明谓词控制流混淆、调试信息剥离~~（2026-12-18，证据：`ClassShieldTransformerTest`、`chainedHardeningRenamesHidesAndRuns`）
- ~~VMP 虚拟化（VmMethodCompiler + ShieldVm 解释器，零 ASM 运行时依赖）~~（2026-12-18，证据：`vmpVirtualizesMethodAndInterpretsCorrectly`、`vmpRejectsUnsupportedInvokeDynamic`）
- ~~原生进程持有主密钥（shield-keyholder.exe + NativeKeyProvider + jar 内释放）~~（2026-12-18，证据：`nativeKeyHolderRunsFromJarExtraction`、`nativeKeyHolderMissingFailsClosed`）
- ~~Spring Boot 嵌套 jar 的 META-INF/services 合并~~（2026-12-18，证据：`springBootServicesAreMergedAcrossNestedJars`）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- VMP 尚不支持 `invokedynamic`（Java 字符串拼接/lambda）、`multianewarray`、`jsr/ret`、`monitorenter/exit`
- 重命名后基于原类名字符串的反射会失效（按项目选择开关）
- Linux/macOS 的原生 helper 需按同一 C 源自行编译（当前仓内预编译产物仅 win-x64）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`ShieldProtector`（链式初始化）、`JarShieldPackager`（打包主流程，输入经 `ShieldSources` 抽象为文件/目录 `ArchiveSource`）、`ShieldBootstrap`/`ShieldLauncher`（运行时入口，无主类时启动器模式）、`ShieldGuard`（许可证/指纹校验 + 选密钥提供者）、`ShieldClassLoader`（按需解密）、`ClassShieldTransformer`（ASM 改写）、`VmMethodCompiler`/`ShieldVm`（VMP）、`NativeKeyProvider`（原生密钥进程）、`ShieldProcessors`（SPI 门户：归档按 order 自动匹配、文件按魔数+后缀自动匹配）、`ShieldTool`（CLI：pack/fingerprint/keygen/inspect/detect/spi）。
- 当前有效口径：条目密钥 = `HMAC-SHA256(master, "chua-shield/entry/v1|" + binding + "|" + label)`；打包与加载两端都经 `sealEntry`/`ShieldKeyProvider.decrypt` 派生；`ShieldVm` 运行时不得依赖 ASM（`VmOps` 复制 Opcodes 常量，已用 `OpCheck` 核对 BAD=0）；`ServiceProvider#list()` 返回键为大写；VMP 解释器用 `current` 下算操作数并在每轮先 `pc = current + 1`（曾漏递增导致死循环与栈溢出）；`DUP/DUP2` 必须递增 sp。
- 原生密钥进程：`NativeKeyProvider` 传 `--keybox <b64> --license <b64> --binding <label>`，stdin/stdout 协议 `D <b64 label> <b64 sealed>` → `K <b64 plain>`；helper 从 jar 同目录或 `META-INF/shield/helper/` 释放到 `%TEMP%/chua-shield-helper-<hash>`，子进程工作目录设为 helper 所在目录以便加载 `libcrypto-3-x64__.dll`。
- 最近一次大任务结论：2026-12-18 移除不可移植的原生方法 DLL/SO 编译（跨平台由 VMP 自定义指令流 .bin 替代，新增 `--vmp-all`）；新增数字常量混淆（`--numbers` + ShieldNumbers）、private 成员名混淆（`--rename-members`）、static final ConstantValue 迁入 `<clinit>` 加密、return 前不透明谓词；反调试/反 Attach 开关存加密 flags 条目；`mvn -o clean test` 60/60，文本编码检查 `BOM=0 NOT_UTF8=0 REPLACEMENT_CHAR=0`。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
