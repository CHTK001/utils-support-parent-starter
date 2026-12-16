# utils-support-tinypinyin-starter

`PinyinFactory` SPI 的 TinyPinyin 实现：基于 [TinyPinyin](https://github.com/biezhi/TinyPinyin) 的 Java 移植版（`io.github.biezhi:TinyPinyin`）将汉字转换为拼音。版本 `4.0.0.51`，JDK 25；引擎内置汉字与城市词典，无需 Android 运行时。

## 能力

- 注册别名 `tiny` 到 `com.chua.common.support.language.pinyin.PinyinFactory` SPI，使 `PinyinFactory.getDefault()` 可加载本实现。
- `transfer(String)` 逐字符转换：中文字符经引擎得到无音调拼音，非中文字符以自身作为拼音项。
- 引擎不提供声调信息，`PinyinItem.mark()` 恒为 `null`。
- SPI 索引由 `@AutoSpi` 编译期自动生成，无需手工维护 `META-INF/extensions`。

## 使用

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-tinypinyin-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

入口统一走 SPI 门面，不直接依赖实现类：

```java
PinyinFactory factory = PinyinFactory.getDefault();
List<Pinyin> result = factory.transfer("中国");
String pinyin = factory.transferSplit("中国"); // "zhong guo"
```

## 依赖

| 坐标 | 来源 | 用途 |
|---|---|---|
| `com.chua:utils-support-common-starter` | 本模块 pom 直接声明 | `PinyinFactory` / `Pinyin` 契约与 `@Spi` 注解 |
| `io.github.biezhi:TinyPinyin` | 本模块 pom 直接声明（版本由根 POM 单源管理） | 拼音引擎（内置词典，传递 `org.ahocorasick:ahocorasick`） |
| `com.chua:utils-support-ast-starter` | 本模块 pom 声明（`provided`） | `@AutoSpi` 编译期 SPI 索引生成，仅编译期使用 |
| `org.junit.jupiter:junit-jupiter` | 本模块 pom 声明（`test`，版本由根 POM BOM 托管） | 门户测试 |

## 测试

`PinyinFactoryTest`（`src/test/java`）是 `PinyinFactory` 的**门户测试**：全部断言经 `PinyinFactory.getDefault()` 完成，同时覆盖 SPI 别名解析与转换规则（小写拼音、非中文字符原样保留、空输入、批量取首字拼音），不单独测试实现内部字符分支，也不 mock 引擎。

本仓默认跳过测试（根 POM `skipTests=true`），执行方式：

```bash
mvn -o test -pl utils-support-tinypinyin-starter -Dmaven.test.skip=false -DskipTests=false
```
