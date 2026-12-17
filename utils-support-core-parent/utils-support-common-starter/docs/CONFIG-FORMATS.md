# 配置格式与解析器矩阵（`ConfigParser`）

> 适用：`com.chua.common.support.config.parser.ConfigParser`（SPI，`ServiceProvider`，不是 JDK `ServiceLoader`）。
> 本文只写源码与实测能对上的事实；标「未实测」的不代表不支持。

## 1. 取用口径

```java
ConfigParser parser = ServiceProvider.of(ConfigParser.class).getExtension("ini"); // 名称大小写不敏感
try (InputStream in = Files.newInputStream(Path.of("app.ini"))) {
    PropertySource cfg = parser.parse("app.ini", in);   // 输入流归调用方，parse 不关闭
    Integer port = cfg.getInteger("server.port", 8080);
}
```

- **同包实现**（`com.chua.common.support.config.parser` 下）靠同包扫描自动登记；
- **跨包实现**必须在 `META-INF/extensions/com.chua.common.support.config.parser.ConfigParser` 写 `别名=实现类FQN`，只写索引不标 `@Spi` 会被静默丢弃；
- 名称没命中时 `getNewExtension` 会回落 `@SpiDefault` 实现（本接口目前没有默认实现，返回 null）；
- 解析失败一律 `log` + 返回 `PropertySource.EMPTY`，不抛异常；空文件返回空属性源（与失败可区分）。

## 2. 格式矩阵

| SPI 名 | 格式 | 实现 | 模块 | 结构 | 编码 | 关键特性 |
| --- | --- | --- | --- | --- | --- | --- |
| `properties` | `.properties` | `PropertiesConfigParser` | common | 扁平点分键 | ISO-8859-1（JDK 语义，非 ASCII 需 `\uXXXX`） | JDK `Properties.load`，注释 `#`/`!` |
| `properties-xml` | JDK XML properties | `PropertiesXmlConfigParser` | common | 扁平点分键 | XML 声明决定 | `Properties.loadFromXML`，需 `<!DOCTYPE properties SYSTEM "http://java.sun.com/dtd/properties.dtd">` |
| `xml` | 普通 XML | `XmlConfigParser` | common | 元素嵌套 Map / `<property name>` 扁平 | XML 声明决定 | 三种形态（嵌套元素、property/entry 键值、同名子元素→列表）；**拒绝 DTD 与外部实体** |
| `json` / `json5` | JSON / JSON5 | `JsonConfigParser` | common | 嵌套 Map；根数组→多属性源 | UTF-8（去 BOM） | 注释、单引号、尾随逗号、未加引号键（Jackson 的 JSON5 特性） |
| `jsonl` | JSON Lines | `JsonlConfigParser` | common | 逐行合并 | UTF-8（去 BOM） | 空行与 `//` 注释跳过；坏行跳过记 debug |
| `yaml` / `yml` | `.yaml` / `.yml` | `YamlConfigParser` | filesystem | 嵌套 Map；根列表→多属性源 | UTF-8 | 多文档 `---` 深度合并（后者覆盖同名叶子键）；`SafeConstructor` 拒绝 `!!类` 标签 |
| `toml` | `.toml` | `TomlConfigParser` | filesystem | 扁平点分键 | UTF-8 | Jackson `jackson-dataformat-toml` |
| `ini` / `cfg` | `.ini` / `.cfg` | `IniConfigParser` | common | **节=分组**，嵌套 Map | UTF-8（去 BOM） | `=`/`:` 分隔、`;`/`#` 注释（行内注释需前置空白）、成对引号与转义、行尾 `\` 续行、重复键后值优先 |
| `dotenv` / `env` | `.env` | `DotenvConfigParser` | common | 扁平键（原样） | UTF-8（去 BOM） | `export KEY=VALUE` 前缀、单引号字面量 / 双引号解转义、`#` 注释 |

## 3. 取值形态（两条路都通）

- **嵌套 Map**（yaml / json / xml 元素 / ini 分组）：`getProperty("server.port")` 逐级穿透；
- **扁平点分键**（properties / properties-xml / xml 的 property 形态 / toml）：`AbstractPropertySource` 在嵌套穿透失败时回落到扁平键精确匹配，因此同一个 `getProperty("server.port")` 同样命中；
- `getProperty("server")` 只有在实现存了分组 Map 时才返回 Map（yaml / json / ini），扁平源返回 null；
- `toMap()` 原样返回实现的结构（嵌套或扁平），需要统一形态时自行 `flatten()`。

## 4. 类型口径

| 原生类型 | 保持字符串 |
| --- | --- |
| `yaml` / `toml` / `json` / `jsonl` | `properties` / `properties-xml` / `xml` / `ini` / `dotenv` |

字符串源的数字/布尔由消费端转换：`getInteger` / `getLong` / `getBoolean` …（`Converter` 全权处理，不做前导零或 `0x10` 推断）。

## 5. 已知边界

- `properties` 是 ISO-8859-1：UTF-8 中文会乱码，需要 `\uXXXX` 或改用 `properties-xml` / `ini` / `dotenv`。
- `xml` 的 `parseAsList` 要求 ≥2 个同名子元素才算列表（单元素列表表达不了）；属性与同名子元素冲突时子元素覆盖属性。
- `xml` / `yaml` 都**不接受** DTD 或 `!!类` 标签：这是安全默认，不是缺陷。
- `ini` 不接受多行引号值（只支持行尾 `\` 续行）；`dotenv` 同样不支持多行引号值。
- `jsonl` 只认 `//` 注释（不认 `#`），坏行静默跳过且不计数。
- `StringToConfigConverter`（`base.converter`）目前**没有消费方**，其唯一实现 `TomlStringToConfigConverter` 是跨包实现却未写索引，因此通过 SPI 取不到；`ini`/`yaml`/`json` 的转换器未提供——在出现真实消费方之前不新增（避免死代码）。
- 未提供：HOCON（离线仓 `com.typesafe:config` 只有 1.2.1）、plist、`.desktop`。需要时按本文口径新增实现 + 索引 + 门户测试。

## 6. 事实来源

- 门户测试：`utils-support-filesystem-starter/src/test/java/com/chua/filesystem/support/config/parser/ConfigParserTest.java`（12 例，覆盖上表除 TOML 特有语义外的全部行）。
- 模块上下文：`utils-support-common-starter/docs/MODULE.md` §4/§7、`utils-support-filesystem-starter/docs/MODULE.md` §4。
