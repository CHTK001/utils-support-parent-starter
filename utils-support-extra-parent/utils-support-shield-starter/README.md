# utils-support-shield-starter

可执行 jar 保护模块：逐类 AES-256-GCM 加密、资源加密、字符串常量加密、重命名混淆、控制流混淆、调试信息剥离、VMP 虚拟化、Ed25519 离线机器绑定、`java -jar` 透明启动引导，以及由原生进程持有主密钥的模式。纯 JDK + ASM 实现，无外部服务、无联网激活。

## 保护能力（全部已实现并有端到端测试）

| 能力 | 实现 | 说明 |
|---|---|---|
| 逐类加密 | `META-INF/shield/c/<sha256>.bin` | 每个类独立 AES-256-GCM 密文；条目名只存类名摘要，原始类路径不保留 |
| 资源加密 | `META-INF/shield/r/<sha256>.bin` | yaml/properties/json/xml/html/text/jar 等敏感资源整份加密；`META-INF/**` 保持明文供框架读取 |
| 字符串常量加密 | `ClassShieldTransformer` + `ShieldStrings.reveal` | `LDC "原文"` 改写为 `LDC "密文"; INVOKESTATIC reveal`，栈帧不变 |
| 重命名混淆 | `ClassRemapper` + `SimpleRemapper` | 除主类与引导类外的业务类统一改成 `x/<base36>`，引用、描述符、注解同步重映射 |
| 控制流混淆 | `ClassShieldTransformer` | 方法入口插入不透明谓词 `ICONST_0; IFEQ cont; <junk>; cont:`，反编译器看到永假分支与死代码 |
| 调试信息剥离 | `ClassReader.SKIP_DEBUG` | 去掉 SourceFile、行号表、局部变量表、方法参数名 |
| VMP 虚拟化 | `VmMethodCompiler` + `ShieldVm` | 按 `class#method` 规则把方法体编译为自定义指令流，原方法只留 `ShieldVm.invoke` 调用桩；指令流作为加密资源存放；解释器运行时零 ASM 依赖 |
| 离线机器绑定 | `MachineFingerprint` + `ShieldKeyBox` | 许可证只存 64 位 SHA-256 机器标签；主密钥被「标签 + 载荷摘要 + 签名 + 盐」派生密钥包裹，换机/篡改不可解 |
| 原生进程持有密钥 | `NativeKeyProvider` + `shield-keyholder.exe`（C/OpenSSL） | 主密钥只在原生进程内存中解开；JVM 每次只发送「标签 + 密文」取回明文，堆内不驻留主密钥；helper 与依赖 DLL 随包携带、运行时释放到临时目录 |
| 许可证 | `LicenseCodec` | Ed25519 签名（JDK 15+），支持永不过期或 N 天有效期 |

### 关于「JVM 反编译不了」

- **磁盘上**：jar 里没有任何业务 class 明文（也看不到原始类名——条目名是类名摘要），JD-GUI / CFR / Procyon 拖进去只能看到 AES-GCM 密文；字符串常量、调试信息也都不在。这一层对任何静态反编译器都不可读。
- **运行时**：JVM 执行前必须把类定义进元空间，明文字节码必然短暂存在于内存（`ClassLoader.defineClass`）。因此不存在「JVM 绝对无法 dump」；本模块把门槛抬到：静态反编译不可读 + 字符串加密 + 控制流/重命名 + VMP + 原生进程持钥（`jmap` 拿不到主密钥）。诚实边界见下。

## SPI 扩展点

全部经 `ServiceProvider` + `META-INF/extensions/` 发现，新增框架/文件类型只需新增实现并登记索引：

| SPI 接口 | 别名 | 实现 | 说明 |
|---|---|---|---|
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `jar`（order 0） | `JarArchiveHandler` | 普通可执行 jar 与库 jar（无 Main-Class 也可打包，启动器传入主类） |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `spring-boot`（order 200） | `SpringBootArchiveHandler` | Spring Boot fat jar：`BOOT-INF/classes/**` 提到根、`BOOT-INF/lib/*.jar` 解包展平、`META-INF/services/*` 合并，真实主类取 `Start-Class` |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `quarkus`（order 190） | `QuarkusArchiveHandler` | Quarkus uber-jar 展平；fast-jar 布局明确拒绝并提示改用 uber-jar |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `micronaut`（order 180） | `MicronautArchiveHandler` | Micronaut shadow/uber jar（`META-INF/micronaut/` 等标记） |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `vertx`（order 170） | `VertxArchiveHandler` | Vert.x 可执行包（`io/vertx/`、`lib/*.jar` 展平） |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `war`（order 160） | `WarArchiveHandler` | WAR：`WEB-INF/classes/**` + `WEB-INF/lib/*.jar` 展平合并 services |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `osgi`（order 150） | `OsgiArchiveHandler` | OSGi bundle 标记识别（启动器模式下保护；容器自有类加载器场景见边界） |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `directory`（order 5） | `DirectoryArchiveHandler` | 解包目录 / Gradle、Maven classes 目录输入 |
| `com.chua.shield.support.spi.ShieldFileProcessor` | `java` | `JavaFileProcessor` | `.class` 走 ASM 全部改写；`.java` 源码视为敏感资源；无扩展名但魔数 `CAFEBABE` 的文件也会被内容嗅探自动路由到本处理器 |
| `com.chua.shield.support.spi.ShieldFileProcessor` | `yaml` / `properties` / `json` / `xml` / `html` / `text` / `jar` | 对应 `*FileProcessor` | 命中后缀即整份加密（`sensitive=true`） |
| `com.chua.shield.support.spi.ShieldFileProcessor` | `default` | `DefaultFileProcessor` | 未命中后缀兜底：不转换、不强制加密 |

### 普通运行 jar / 库 jar / 其它框架

- **普通可执行 jar**（有 `Main-Class`）：`java -jar app-shield.jar` 直接运行，行为不变。
- **普通库 jar / 无 Main-Class 的 jar**：打包后支持两种启动器方式：
  ```bash
  java -jar app-shield.jar <主类全名> [参数...]
  java -cp app-shield.jar com.chua.shield.support.runtime.ShieldLauncher <主类全名> [参数...]
  ```
  若在打包时用 `.withMainClass("demo.App")` / `--main demo.App` 指定主类，则清单直接带真实主类，仍可 `java -jar app-shield.jar` 无参运行。
- **解包目录**（Gradle/Maven classes、解包运行目录）：直接把目录传给 `--in` / `ShieldProtector.of(dir)`。
- **自动切换**：`ShieldProcessors.archiveHandlerFor(ArchiveSource)` 按 order 降序检查文件内容（清单属性 + 条目布局），无需手工指定框架；`ShieldTool detect --in <file-or-dir>` 可查看某个文件会被哪个 SPI 处理器接管。文件级同理：`fileProcessorFor(name, content)` 先看字节码魔数再看后缀。
### Spring Boot 资源分离加密

- **lib 资源分离（thin 布局：`app.jar` + `lib/*.jar` 目录）**：`spring-boot` 处理器识别 `Start-Class` 的 thin jar，只加密 app 的类与资源；`lib/*.jar` 保持独立不并入受保护 jar。清单 `Class-Path` 会按**输出 jar 所在目录**自动重写为相对路径（输入清单没有 `Class-Path` 时自动扫描输入同目录的 `lib/*.jar`），所以输出到别的目录（如 `out/app-shield.jar`）也能正确加载 `../lib/*.jar`。
- **加密资源可通过 URL/目录访问**：除 `getResourceAsStream` 直接解密成流外，`ShieldClassLoader` 还会把加密资源（`static/**`、`templates/**`、`conf/*.yml` 等）按需解密到临时目录 `java.io.tmpdir/chua-shield-res-*`，使 `getResource` / `getResources` 返回 `file:` URL、目录前缀（如 `getResource("static/")`）可被 Spring 的 `ClassPathResource` / 静态资源处理器正常解析；类加载器关闭时自动清理临时目录。
- 资源索引（逻辑资源名列表）加密存放在 `META-INF/shield/res.idx`，不暴露原始文件名到目录列表。

- 注意：启用 `withRename()` 时必须同时提供主类（`--main`/`withMainClass`）；没有主类时打包会直接报错，避免重命名后启动器不知道主类。

## 获取当前电脑指纹与绑定

```java
// 编程入口（两者等价；另有 MachineFingerprint.label() / MachineFingerprint.current()）
String fingerprint = ShieldProtector.currentMachineFingerprint();
String fingerprint2 = MachineFingerprint.label();   // 64 位十六进制 SHA-256 标签
```

命令行入口（在目标机器上执行）：

```bash
java -cp utils-support-shield-starter.jar com.chua.shield.support.cli.ShieldTool fingerprint
```

绑定方式：本机打包直接 `.withCurrentMachine()`；给远端目标机打包时，先在目标机运行上面的 `fingerprint`（或调用 `ShieldProtector.currentMachineFingerprint()`）拿到 64 位标签，再链式传入 `.withBinding(标签)`（CLI：`--binding 标签`）。运行时指纹不匹配会拒绝启动并打印当前机器指纹便于对照。

## 链式初始化

```java
ShieldOptions.Result result = ShieldProtector.of(Path.of("app.jar"))
        .withKeyFile(Path.of("shield-key.txt"))
        .withAppId("demo-app")
        .withCurrentMachine()        // 或 .withPortable() / .withBinding(64位指纹)
        .withDefaultHardening()      // 字符串加密 + 控制流混淆 + 重命名 + 调试剥离 + 入口填充 2 条
        .withVmpRule("demo.Calc#compute")
        .withNativeKey()             // 可选：原生密钥进程持钥
        .withKeyHelper(Path.of("shield-keyholder.exe").toString())
        .pack(Path.of("app-shield.jar"));
```

- `withDefaultHardening()`：一键打开字符串加密、控制流混淆、重命名、调试信息剥离、入口填充。
- `withFullProtection()`：默认加固 + 原生密钥进程。
- 单个开关：`withObscureStrings` / `withControlFlow` / `withRename` / `withStripDebug` / `withPadding` / `withEncryptSuffixes` / `withVmpRules` / `withNativeKey` / `withKeyHelper` / `withValidityDays`。
- 也可以 `ShieldOptions.builder()` 逐项构造，或用 `ShieldOptions#toBuilder()` 在已有选项上继续链式追加。

## 命令行

模块打包会额外生成独立可执行 jar `target/utils-support-shield-starter-<version>-cli.jar`（内嵌 ASM，不依赖 common-starter，可直接 `java -jar` 运行，无需 `-cp` 拼依赖）：

```bash
# 1) 生成 Ed25519 签发密钥（私钥留在发布方，公钥随许可证内嵌进 jar）
java -jar utils-support-shield-starter-4.0.0.51-cli.jar keygen --out shield-key.txt

# 2) 采集当前电脑指纹（绑定模式下用，输出 label=64位指纹 与 --binding 提示）
java -jar utils-support-shield-starter-4.0.0.51-cli.jar fingerprint

# 3) 直接加密/打包（普通 jar 或 Spring Boot/Quarkus/Micronaut/Vert.x/WAR/目录 自动识别）
java -jar utils-support-shield-starter-4.0.0.51-cli.jar pack \
  --in app.jar --out app-shield.jar --key shield-key.txt --app-id demo-app \
  --binding <64位指纹|portable> --days 0 --all --vmp demo.Calc#compute

# 4) 检查保护包（清单、许可证、加密条目、密钥提供者）
java -jar utils-support-shield-starter-4.0.0.51-cli.jar inspect --jar app-shield.jar

# 5) 自动识别某个输入会被哪个归档 SPI 处理器接管
java -jar utils-support-shield-starter-4.0.0.51-cli.jar detect --in app.war

# 6) 列出已发现的归档处理器与文件处理器
java -jar utils-support-shield-starter-4.0.0.51-cli.jar spi
```

如本地已有完整依赖 classpath，也可用模块主 jar 运行：
`java -cp utils-support-shield-starter-4.0.0.51.jar:<deps> com.chua.shield.support.cli.ShieldTool fingerprint`。
重新生成 CLI jar：`mvn -o -DskipTests package -f utils-support-shield-starter/pom.xml`。

`pack` 选项：`--strings`、`--control-flow`、`--rename`、`--strip-debug`、`--padding N`、`--vmp class#method,class2#*`、`--main <主类>`、`--native-key`、`--key-helper <file>`、`--no-resources`；`--all` 等价于打开 strings/control-flow/rename/strip-debug/native-key。

打包产物用法不变：`java -jar app-shield.jar`。启动时依次校验清单/许可证/机器指纹 → 按 `Shield-Key-Provider` 选择密钥提供者 → 由 `ShieldClassLoader` 按需解密类与资源 → 反射调用真实主类。失败时退出码 3（许可证/解密类错误）并输出可读提示。

## 原生密钥进程（shield-keyholder）

- 源码：`src/main/native/shield_keyholder.c`（OpenSSL EVP 实现 AES-256-GCM / SHA-256 / HMAC-SHA256）。
- 预编译产物：`src/main/native/bin/win-x64/{shield-keyholder.exe, libcrypto-3-x64__.dll}`。
- 重新构建（Windows / Strawberry Perl 自带 OpenSSL）：

```powershell
gcc -O2 -o shield-keyholder.exe shield_keyholder.c `
    -I C:\Strawberry\c\include -L C:\Strawberry\c\lib `
    -lcrypto -lws2_32 -lcrypt32 -lbcrypt -lz -luser32 -ladvapi32 -lgdi32
```

- 打包时 `--key-helper` 指向 helper exe（同目录的 `.dll/.so` 会被一起打进 `META-INF/shield/helper/`）；运行时若 jar 同目录没有 helper，会释放到 `${java.io.tmpdir}/chua-shield-helper-<hash>/` 并拉起；也可用 `-Dshield.keyhelper=<绝对路径>` 覆盖。
- 找不到 helper 时 fail-closed，不会静默回退 JVM 内解密。

## 依赖

- `org.ow2.asm:asm` / `asm-tree` / `asm-commons`：字节码改写与 VMP 编译（版本由根 POM `dependencyManagement` 单源管理）。
- `com.chua:utils-support-common-starter`：`ServiceProvider` / `@Spi` SPI 门户，仅打包期使用；受保护 jar 运行时只携带 `com.chua.shield.support.{runtime,crypto,format,license,machine}` 纯 JDK 类（`ShieldVm` 自身不依赖 ASM）。
- `org.junit.jupiter:junit-jupiter`（test）。

## 测试

```bash
mvn -o test -f utils-support-shield-starter/pom.xml -Dmaven.test.skip=false -DskipTests=false
```

46 个用例，覆盖：AES-GCM/AAD/密钥派生/主密钥信封、许可证签发校验与篡改、机器指纹稳定性与当前机器指纹绑定、独立 CLI jar 的 SPI 索引回落发现、普通可执行 jar/普通库 jar（启动器模式）/Spring Boot fat jar/Spring Boot thin（lib 分离 + Class-Path 重写）/加密资源 URL 解析/WAR/解包目录 端到端打包 + 真实 `java -jar`、Micronaut/Vert.x/Quarkus uber/OSGi 按内容自动切换处理器、Quarkus fast-jar 拒绝、换机拒绝、许可证篡改拒绝、SPI 发现与后缀+魔数路由、链式加固（重命名/控制流/调试剥离/字符串加密）端到端、VMP 方法解释执行、VMP 拒绝 invokedynamic、原生密钥进程（从 jar 释放 helper + DLL 执行）、helper 缺失 fail-closed、Spring Boot 嵌套 jar `META-INF/services` 合并。

## 未实现 / 边界

- **VMP 指令子集**：不支持 `invokedynamic`（Java 字符串拼接 `+`、lambda 会生成它）、`multianewarray`、`jsr/ret`、`monitorenter/exit`；命中时打包直接报错并指明方法，不做静默降级。
- **重命名**：主类与引导类保持原名；被重命名的类若被字符串反射（`Class.forName("原类名")`）引用会失效，需按实际项目选择开关（Spring Boot 自动扫描 + 重命名请先实测）。
- **Spring Boot**：展平后嵌套 jar 的其它 `META-INF/*` 仅 `services` 做了合并；多版本 jar 不支持。
- **绝对安全不存在**：JVM 运行时元空间必然有明文类；原生模式解决了「JVM 堆里拿不到主密钥」，但不能阻止有调试权限的攻击者 dump 元空间后反汇编单类。本模块定位是抬高门槛，不是神话。
