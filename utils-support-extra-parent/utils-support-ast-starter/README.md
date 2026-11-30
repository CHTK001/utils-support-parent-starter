# utils-support-ast-starter

基于 javac Tree API 的编译期注解处理器集合：在编译阶段读取注解并改写方法体或生成资源文件，运行期没有反射、代理或额外依赖。

## 安装

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-ast-starter</artifactId>
    <version>4.0.0.51</version>
    <scope>provided</scope>
</dependency>
```

模块通过 `META-INF/services/javax.annotation.processing.Processor` 登记 10 个处理器，引入后由 javac 自动发现。注解保留策略均为 `SOURCE`，不会进入 class 文件。

## 编译器参数

处理器直接使用 `com.sun.tools.javac.*`，编译时需要 `--add-exports` / `--add-opens`。本模块 POM 已为自己的构建配置完整参数；消费方在同样使用这些处理器时，也需要在自己的 `maven-compiler-plugin` 中提供对应参数：

```xml
<plugin>
    <groupId>org.apache.maven.plugins</groupId>
    <artifactId>maven-compiler-plugin</artifactId>
    <configuration>
        <compilerArgs>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED</arg>
            <arg>--add-exports</arg>
            <arg>jdk.compiler/com.sun.tools.javac.jvm=ALL-UNNAMED</arg>
            <arg>-J--add-opens=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED</arg>
            <arg>-J--add-opens=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED</arg>
            <arg>-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED</arg>
            <arg>-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED</arg>
        </compilerArgs>
    </configuration>
</plugin>
```

缺少这些参数时，处理器类可能在 javac 内部初始化阶段失败；这不是注解写法问题。完整参数以本模块 `pom.xml` 为准。

## 注解总表

| 注解 | 目标 | 参数 | 编译期行为 |
| --- | --- | --- | --- |
| `@DefaultValue` | 参数 | `String[] value()` | 参数为 `null` 时按类型赋默认值；支持 String、基本类型/包装类、数组、枚举 |
| `@CleanNull` | 参数（注解声明也允许方法） | `String[] value()`，默认 `null` / `N/A` / `undefined` / `-` / `--` | 当前处理器只处理被标注参数：命中关键词的字符串转为 `null`，数值上下文转为 0 |
| `@PadTruncate` | 参数 | `start=0`、`end=Integer.MAX_VALUE`、`padChar=' '` | 短于 `start` 左填充，长于 `end` 截断；仅 String |
| `@Trim` | 参数 | 无 | 对 String 参数调用 `trim()`；仅 String |
| `@Retry` | 方法 | `times=3`、`delay=100`、`maxDelay=5000`、`strategy=FIXED` | 把方法体包进重试循环；`EXPONENTIAL` 时按指数退避，`maxDelay` 封顶 |
| `@Timed` | 方法 | 无 | 用 `System.nanoTime()` 计时，在 `finally` 输出毫秒耗时；有 `log` 字段优先用日志，否则 `System.err` |
| `@Trace` | 方法 | `includeArgs=false`、`depth=0` | 注入 traceId 与耗时日志；子方法继承父 traceId，`TRACE_ENABLED=false` 可关闭 |
| `@AutoClose` | 参数 | 无 | 方法体包进 `try/finally`，对非空参数调用 `close()` 并忽略关闭异常；参数须实现 `AutoCloseable` |
| `@Virtual` | 方法 | 无 | 方法体改为 `Thread.startVirtualThread(...)` 执行；仅支持 `void` 返回类型，受检异常包装为 `RuntimeException` |
| `@AutoSpi` | 类型 | `String[] value()`、`String[] name()` | 生成/追加 `META-INF/extensions/<接口全限定名>` 索引，自动去重 |

## 参数处理示例

```java
import com.chua.ast.support.annotation.*;

public void createUser(
        @DefaultValue("guest") String name,
        @CleanNull String phone,
        @Trim String email,
        @PadTruncate(start = 6, end = 20, padChar = '0') String code) {
    // 编译后：name 为空时赋 "guest"；phone 命中污染词时置 null；
    // email 去首尾空白；code 不足 6 位左补 0，超过 20 位截断
}
```

`@DefaultValue` 的字符串形式会按参数类型转换：

```java
public void configure(
        @DefaultValue("42") int count,
        @DefaultValue("true") boolean enabled,
        @DefaultValue({"admin", "user"}) String[] roles,
        @DefaultValue("SECONDS") java.util.concurrent.TimeUnit unit) {
    // 基本类型没有 null 语义，已赋值时保持不变
}
```

## 方法增强示例

```java
import com.chua.ast.support.annotation.*;

public class OrderService {
    @Timed
    @Trace(includeArgs = true, depth = 3)
    @Retry(times = 3, delay = 100, maxDelay = 5_000,
            strategy = Retry.RetryStrategy.EXPONENTIAL)
    public void submit(String orderId) {
        // 编译后：计时 + 链路追踪 + 指数退避重试
    }

    @Virtual
    public void warmUp() {
        // 编译后：方法体在虚拟线程中执行；返回类型必须为 void
    }

    public void read(@AutoClose InputStream input) throws IOException {
        // 编译后：finally 中关闭 input，关闭异常被忽略
        input.read();
    }
}
```

`@Retry` 只负责重试编排，不会改变异常类型；重试耗尽后仍抛出最后一次异常。`@Virtual` 是“提交到虚拟线程后立即返回”，调用方不能通过它获得执行结果或感知内部异常，需要结果时应改用 `Future` / `CompletableFuture` 显式建模。

## @AutoSpi 生成 SPI 索引

```java
import com.chua.ast.support.annotation.AutoSpi;

@AutoSpi(value = "com.chua.common.support.ai.embedding.EmbeddingClient", name = "minilm")
public class MiniLMEmbeddingClient implements EmbeddingClient {
    // 生成 META-INF/extensions/com.chua.common.support.ai.embedding.EmbeddingClient:
    // minilm=...MiniLMEmbeddingClient
}

@AutoSpi
public class BgeEmbeddingClient implements EmbeddingClient {
    // 接口自动推导；别名优先取 @Spi/@Extension，否则按类名去掉接口名推导
}
```

规则：

- `value` 缺省时递归收集实现类及其父类实现的全部非 JDK 接口，每个接口生成一份索引。
- `name` 缺省时依次取类上的 `@Spi`、`@Extension`，最后按「类名去掉接口名」推导；派生结果保留原大小写（`MiniLMEmbeddingClient` → `MiniLM`），不会自动转小写。
- 索引文件已存在时读取后追加并去重，不覆盖手工维护的其它行。
- 实现类已带 `@Spi`/`@Extension` 时，运行时注解优先；索引里只为该接口生成一条裸类名发现行，不再为每个别名重复写行。
- 显式 `name` 与 `@Spi`/`@Extension` 同时存在时，运行期以注解名为准，处理器会给出编译告警。

## 边界

- 只处理注解所在编译单元；已编译的依赖 jar 不会因为引入本模块而被改写。
- 不做跨方法/跨类的数据流分析；参数注解只影响被标注参数所在方法的方法体开头。
- 不替代 Lombok：两者都改写 AST，同一方法上叠加多个处理器时的顺序由 javac 与处理器自身声明决定，避免对同一段代码做重复包裹。
- 运行期没有本模块依赖；`provided` 即可，不需要打进产物。

返回 [扩展工具目录](../README.md) / [完整目录](../../README.md)。
