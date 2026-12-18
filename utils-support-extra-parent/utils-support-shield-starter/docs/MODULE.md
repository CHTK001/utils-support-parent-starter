# MODULE.md

模块：utils-support-shield-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-extra-parent/utils-support-shield-starter｜构建：pom.xml｜最后更新：2026-12-18

## 1. 模块说明

字节码/制品防护工具包（纯 Java，无 Spring）：ASM 字节码变换（`ClassShieldTransformer` / `JarShieldPackager`）配合自定义类加载器（`ShieldClassLoader` / `ShieldBootstrap`）把类名、字符串常量做加密重写，AES-GCM 作为载荷加密算法，机器指纹（`MachineFingerprint`）绑定运行环境，许可证载荷（`LicensePayload` / `LicenseCodec` / `LicenseKeyFiles`）做授权校验，`ShieldGuard` 在运行期做完整性/许可门控；`cli/ShieldTool` 提供命令行入口（打包与发证）。

- 上游：仅 `org.ow2.asm:asm`（字节码写入；测试用 junit-jupiter）。
- 下游：仓库内无模块直接依赖（属于打包/发布侧工具，按需引入或独立运行）。
- 装配入口：无 Spring 自动配置、无 `META-INF/spring` 与 `META-INF/extensions` 索引；入口是 `cli/ShieldTool` 的 `main` 与各公开静态工具类。
- 与相邻模块的协作：不参与业务装配；宿主若使用其产物，运行时依赖 `runtime/ShieldBootstrap` 启动自定义加载器。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 类/字符串加密重写（ASM） | 支持 | `pack/ClassShieldTransformer.java`、`runtime/ShieldStrings.java` |
| 可执行 jar 打包 | 支持 | `pack/JarShieldPackager.java`、`pack/ShieldOptions.java` |
| AES-GCM 载荷加解密 | 支持 | `crypto/AesGcm.java`、`crypto/CryptoSupport.java` |
| 密钥派生与密钥盒 | 支持 | `crypto/KeyDerivation.java`、`crypto/ShieldKeyBox.java` |
| 机器指纹绑定 | 支持 | `machine/MachineFingerprint.java` |
| 许可证编码/解析/密钥文件 | 支持 | `license/LicenseCodec.java`、`license/LicenseKeyFiles.java`、`license/LicensePayload.java` |
| 运行期加载与门控 | 支持 | `runtime/ShieldBootstrap.java`、`runtime/ShieldClassLoader.java`、`runtime/ShieldGuard.java` |
| 命令行工具 | 支持 | `cli/ShieldTool.java`（`main`） |
| Spring 装配 / Bean | 不支持 | 源码内 `@Configuration`/`@AutoConfiguration`/`@Bean` = 0（`docs/beans.md`） |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 本模块无 SPI 提供与消费 | — | — | utils-support-shield-starter | 不支持 | `src/main/resources/META-INF` 不存在；源码内 `@Spi` 命中 0 |

## 4. 任务：已完成

- ~~补齐模块上下文文档与生成文档~~（2026-12-18，证据：七章结构 + 编码校验；`docs/architecture.md`、`dependencies.md`、`annotations.md`、`configuration.md`、`beans.md` 由 `ops/gen-module-arch-docs.mjs` 生成，`docs/apis` 无配置项）

## 5. 任务：进行中

- （无）

## 6. 任务：未完成

- 加密产物的**端到端可用性**未验收（原因：需要真实打包一次受保护 jar 并在独立 JVM 里用 `ShieldBootstrap` 启动；当前仅静态检查与单测；前置：选定一个可丢弃的示例 jar 做打包→运行验证）

## 7. 上下文说明（大任务后必更新）

- 关键类：`ShieldTool`（CLI 入口）、`ClassShieldTransformer` + `JarShieldPackager`（打包侧）、`ShieldBootstrap` + `ShieldClassLoader` + `ShieldGuard`（运行侧）、`AesGcm`/`KeyDerivation`/`ShieldKeyBox`（密码学）、`MachineFingerprint`（环境绑定）、`License*`（授权）。
- 当前有效口径：纯 Java 工具模块，不注册任何 Spring 组件、不提供 SPI、无 `@ConfigurationProperties`；能力通过静态方法与 CLI 使用，不要在宿主里期待自动装配。
- 易踩坑：加密后的类必须由 `ShieldClassLoader` 加载，普通 classpath 直接加载会得到损坏的字节码；许可证与机器指纹必须同源生成，跨机器拷贝会校验失败。
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
