# utils-support-shield-starter

可执行 jar 保护模块：逐类 AES-256-GCM 加密、资源加密、字符串常量加密、离线机器绑定（Ed25519 许可证）与 `java -jar` 透明启动引导。纯 JDK + ASM 实现，无外部服务、无联网激活。

## 保护什么

| 能力 | 实现 | 说明 |
|---|---|---|
| 逐类加密 | `META-INF/shield/c/<sha256>.bin` | 每个类独立 AES-256-GCM 密文；条目名只存类名摘要，原始类路径不保留 |
| 资源加密 | `META-INF/shield/r/<sha256>.bin` | yaml/properties/json/xml/html/text/jar 等敏感资源整份加密；`META-INF/**` 保持明文供框架读取 |
| 字符串常量加密 | `ClassShieldTransformer` + `ShieldStrings.reveal` | `LDC "原文"` 改写为 `LDC "密文"; INVOKESTATIC reveal`，栈帧不变 |
| 指令填充 | `ClassShieldTransformer` | 方法入口插入 `ICONST_0; POP` 空指令（构造器除外） |
| 离线机器绑定 | `MachineFingerprint` + `ShieldKeyBox` | 许可证只存 64 位 SHA-256 机器标签；主密钥被「标签 + 许可证载荷摘要 + 签名 + 盐」派生密钥包裹，换机/篡改不可解 |
| 许可证 | `LicenseCodec` | Ed25519 签名（JDK 15+），许可证自带公钥；支持永不过期或 N 天有效期 |

> 边界：本模块**不提供**原生进程持有密钥、VMP 虚拟化、完整控制流混淆。运行时明文 class 仍会出现在元空间，这是 JVM 执行模型的固有限制；字符串/指令改写保持栈帧不变，因此不改变业务语义。

## SPI 扩展点

全部经 `ServiceProvider` + `META-INF/extensions/` 发现，新增框架/文件类型只需新增实现并登记索引：

| SPI 接口 | 别名 | 实现 | 说明 |
|---|---|---|---|
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `jar` | `JarArchiveHandler` | 普通可执行 jar，真实主类取 `Main-Class` |
| `com.chua.shield.support.spi.ShieldArchiveHandler` | `spring-boot` | `SpringBootArchiveHandler` | Spring Boot fat jar：`BOOT-INF/classes/**` 提到根、`BOOT-INF/lib/*.jar` 解包展平，真实主类取 `Start-Class` |
| `com.chua.shield.support.spi.ShieldFileProcessor` | `java` | `JavaFileProcessor` | `.class` 走 ASM 改写，`.java` 源码视为敏感资源 |
| `com.chua.shield.support.spi.ShieldFileProcessor` | `yaml` / `properties` / `json` / `xml` / `html` / `text` / `jar` | 对应 `*FileProcessor` | 命中后缀即整份加密（`sensitive=true`） |
| `com.chua.shield.support.spi.ShieldFileProcessor` | `default` | `DefaultFileProcessor` | 未命中后缀兜底：不转换、不强制加密 |

## 命令行

```bash
# 1) 生成 Ed25519 签发密钥（私钥留在发布方，公钥随许可证内嵌进 jar）
java -cp utils-support-shield-starter.jar com.chua.shield.support.cli.ShieldTool keygen --out shield-key.txt

# 2) 采集目标机器指纹（绑定模式下用）
java -cp utils-support-shield-starter.jar com.chua.shield.support.cli.ShieldTool fingerprint

# 3) 打包（普通 jar 或 Spring Boot fat jar 自动识别）
java -cp utils-support-shield-starter.jar com.chua.shield.support.cli.ShieldTool pack \
  --in app.jar --out app-shield.jar --key shield-key.txt --app-id demo-app \
  --binding <64位指纹|portable> --days 0 --strings --padding 2

# 4) 检查保护包（清单、许可证、加密条目统计）
java -cp utils-support-shield-starter.jar com.chua.shield.support.cli.ShieldTool inspect --jar app-shield.jar

# 5) 列出已发现的归档处理器与文件处理器
java -cp utils-support-shield-starter.jar com.chua.shield.support.cli.ShieldTool spi
```

打包产物用法不变：`java -jar app-shield.jar`。启动时依次校验清单/许可证/机器指纹 → 解开主密钥 → 安装字符串密钥 → 由 `ShieldClassLoader` 按需解密类与资源 → 反射调用真实主类。失败时退出码 3（许可证/解密类错误）并输出可读提示。

## 编程入口

```java
ShieldOptions options = ShieldOptions.builder()
        .appId("demo-app")
        .keyFile(Path.of("shield-key.txt"))
        .binding(null)              // null/portable = 不绑定机器；64 位指纹 = 一机一包
        .validityDays(0)            // 0 = 永不过期
        .obscureStrings(true)
        .padding(2)
        .build();
ShieldOptions.Result result = JarShieldPackager.pack(Path.of("app.jar"), Path.of("app-shield.jar"), options);
```

## 依赖

- `org.ow2.asm:asm`：字节码改写（版本由根 POM `dependencyManagement` 单源管理）。
- `com.chua:utils-support-common-starter`：`ServiceProvider` / `@Spi` SPI 门户，仅打包期使用；受保护 jar 运行时只携带 `com.chua.shield.support.{runtime,crypto,format,license,machine}` 纯 JDK 类。
- `org.junit.jupiter:junit-jupiter`（test）。

## 测试

```bash
mvn -o test -f utils-support-shield-starter/pom.xml -Dmaven.test.skip=false -DskipTests=false
```

覆盖：AES-GCM/AAD/密钥派生/主密钥信封、许可证签发校验与篡改、机器指纹稳定性、普通 jar 与 Spring Boot fat jar 端到端打包+`java -jar` 启动、换机拒绝、许可证篡改拒绝、SPI 发现与后缀路由。
