# utils-support-extra-parent

字节码、序列化、JSON、脚本引擎、Mock 与日期解析等通用工具扩展的 Maven 聚合模块。版本 `4.0.0.51`，JDK 25；各能力通过具体 jar 安装。

## 模块目录

| 模块 README | 主要能力 |
|---|---|
| [asm](utils-support-asm-starter/README.md) | ASM/Javassist 代理与字节码操作 |
| [ast](utils-support-ast-starter/README.md) | javac 编译期注解处理；需要配置处理器与 JDK exports |
| [date](utils-support-date-starter/README.md) | 自然语言时间解析 |
| [enhance](utils-support-enhance-starter/README.md) | Emoji、Linux.do 与云效（yunxiao）客户端等增强工具 |
| [fastjson](utils-support-fastjson-starter/README.md) | Fastjson JsonProvider 与统一注解适配 |
| [fory](utils-support-fory-starter/README.md) | Apache Fory 序列化 |
| [gson](utils-support-gson-starter/README.md) | Gson JsonProvider 与统一注解适配 |
| [groovy](utils-support-groovy-starter/README.md) | Groovy 脚本引擎（ScriptMarker/ScriptProvider，SPI `groovy`）与模板 |
| [json](utils-support-json-starter/README.md) | JSONPath 表达式解析与数据提取 |
| [mock](utils-support-mock-starter/README.md) | MockString 合成数据工具；不代表真实业务数据 |
| [protobuf](utils-support-protobuf-starter/README.md) | Protostuff 注解驱动编解码 |
| [serialize](utils-support-serialize-starter/README.md) | Kryo/JSON/Java 等序列化 SPI |
| [shield](utils-support-shield-starter/README.md) | 可执行 jar 保护：逐类加密、资源加密、Ed25519 离线机器绑定（SPI `jar`/`spring-boot` 归档与 `java`/`yaml` 等文件处理器） |
| [zstd](utils-support-zstd-starter/README.md) | SipStreamCompressor 的 Zstd 扩展；未登记到本父 POM |

## 安装与选择

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-fory-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

JSON/序列化适配通过 common 的统一 SPI 使用，见对应模块示例。AST 是编译期处理器，不能把普通运行依赖当作处理器配置。

2026-12-18 按能力族归位：`tika` / `video-processor` 迁入 filesystem，`desktop` 迁入 cloud，`flow` 迁入 datatask，`multipart` 迁入 network，`oshi` / `metrics` / `affinity` 迁入 runtime；`zstd` 仍未登记到根 reactor。extra 只保留字节码/AST、序列化与 JSON、脚本引擎、Mock 与日期解析。

仓库根构建：`mvn -pl utils-support-extra-parent -am compile -DskipTests`。返回 [完整目录](../README.md)。
