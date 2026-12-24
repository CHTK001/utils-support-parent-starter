# utils-support-common-starter

> utils 体系的**契约层 + 基础实现层**：全部 SPI 接口、通用工具类、文件系统抽象、网络/任务/AI/存储等子系统的公共门面都在这里；具体协议、驱动、平台能力由同仓各 `*-starter` 模块通过 SPI 扩展。
>
> 版本：`4.0.0.50`｜JDK：`25`（`maven.compiler.release=25`，含 `--enable-preview`）｜包名：`com.chua.common.support`

---

## 目录

- [1. 模块定位](#1-模块定位)
- [2. 包地图](#2-包地图)
- [3. 核心机制](#3-核心机制)
  - [3.1 SPI 服务发现](#31-spi-服务发现)
  - [3.2 类型转换 Converter](#32-类型转换-converter)
  - [3.3 序列化](#33-序列化)
  - [3.4 轻量 IoC 容器 ObjectContext](#34-轻量-ioc-容器-objectcontext)
  - [3.5 配置解析与属性源](#35-配置解析与属性源)
- [4. 基础工具（utils 包）](#4-基础工具utils-包)
- [5. 集合与并发](#5-集合与并发)
- [6. 文件、归档与存储](#6-文件归档与存储)
- [7. 网络](#7-网络)
- [8. 任务与流程](#8-任务与流程)
- [9. AI](#9-ai)
- [10. 数据、WAL 与向量](#10-数据wal-与向量)
- [11. 导出、文档与图像](#11-导出文档与图像)
- [12. 平台与运维](#12-平台与运维)
- [13. 其它子系统](#13-其它子系统)
- [14. SPI 扩展点总表](#14-spi-扩展点总表)
- [15. 配置项与系统属性](#15-配置项与系统属性)
- [16. 扩展开发](#16-扩展开发)
- [17. 构建与依赖](#17-构建与依赖)
- [18. 边界：这些能力不在本模块](#18-边界这些能力不在本模块)
- [19. 文档索引](#19-文档索引)

---

## 1. 模块定位

### 1.1 Maven 坐标

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-common-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

### 1.2 它是什么 / 不是什么

| 维度 | 是 | 不是 |
| --- | --- | --- |
| 抽象 | 定义 SPI 接口与统一门面（`FileSystem`、`Server`、`ChatClient`、`VectorStorage`、`WalLog`、`FileStorage` 等） | 不绑定具体厂商 |
| 实现 | 默认实现（JDK 文件系统、JDK HttpServer、内存向量库、JSON 序列化等纯 JDK 能力） | 不追求覆盖所有平台 |
| 依赖 | 只依赖 guava / jackson / reactor / eclipse-collections / slf4j / lombok | 不依赖 Spring、不依赖数据库驱动、不依赖 AI SDK |

**判断口径**：只与 JDK 有关的通用能力放本模块；需要第三方协议栈、驱动或平台账号的，放对应 `*-starter` 并用 SPI 注册。

### 1.3 规模

- Java 源文件约 **2090** 个，顶层包 **57** 个。
- SPI 扩展声明文件 **62** 个（`src/main/resources/META-INF/extensions/`）。
- 同时内置 GraalVM `native-image` 的 `reflect-config.json` / `proxy-config.json` / `resource-config.json`。

### 1.4 常用能力速查

| 需求 | 入口 | 说明 |
| --- | --- | --- |
| 发 HTTP 请求 | `network.client.HttpClientFactory` | 链式 + 同步/异步（`Mono`）+ cURL 互转 |
| 换 HTTP 底层 | `HttpClientFactory.getClient("okhttp")` | 执行器 SPI：okhttp / httpclient5 / jdk |
| 起 HTTP/TCP 服务 | `network.server.ServerBuilder` | IP、端口、路由、过滤器一步配 |
| 文件读写/压缩 | `file.FileSystem` | csv/json/xml/txt/zip/tar，按扩展名自动推断 |
| 下载大文件 | `network.download.Downloader` | 多线程、限速、断点、MD5、自动解压 |
| 对象存储 | `storage.FileStorage` | S3/OSS/COS/MinIO 统一模型 |
| AI 对话 | `ai.chat.ChatClient` | 同步/流式/异步、工具、图片、视频 |
| 知识库/RAG | `ai.rag.RagClient` | 文档导入、切分、检索 |
| 定时任务 | `task.scheduler.TimeScheduler` | cron / 固定频率 / 固定延迟 |
| 任务分发 | `taskdistribution.manager.TaskManager` | 状态机、重试、持久化、恢复 |
| 轻量 IoC | `objects.DefaultObjectContext` | `createWithInitize()` 拿到即用 |
| 类型转换 | `converter.Converter` | 标量/集合/枚举/日期/Bean |
| SPI 扩展 | `spi.ServiceProvider` | `getExtension("name")`、优先级、降级代理 |
| 配置读取 | `config.parser.ConfigParser` + `PropertySource` | properties / properties-xml / xml / json / jsonl / ini / dotenv，见 `docs/CONFIG-FORMATS.md` |
| 数据大小 | `math.unit.size.SizeValue` | `SizeValue.parse("12MB")` |
| 目录监听 | `lang.directory.DirectoryWatcher` | 新增/修改/删除事件 |
| 二维码 | `image.QrCode` + `lang.qr.*` | 接口与样式；生成实现在 zxing-starter |
| 命令执行 | `lang.cmd.Cmd` / `CliTool` | 外部命令、tshark/aria2/nvidia-smi |
| 主机指纹 | `utils.SystemUtils` / `host.HostIdentity` | 不可变信息 + 相似度校验 |
| 数据库连接池 | `concurrent.pool.ConnectionPool` | 自带池化、校验、空闲回收 |

---

## 2. 包地图

按业务域分组，数量为该顶层包（含子包）的 `.java` 文件数，统计时点见文末版本。

| 包 | 数量 | 职责 | 代表类型 |
| --- | --- | --- | --- |
| `lang` | 359 | 语言层：算法、AST/表达式、Bean 路径、基准、CLI、数据源引擎、日期、目录轮询、文档、JSON、占位符、进程、二维码、脚本、模板、视图解析 | `lang.json.Json`、`lang.datasource.engine.Engine`、`lang.process.ProgressBar`、`lang.view.ViewParser` |
| `network` | 382 | HTTP 客户端、服务端、协议、RPC、发现、下载、SSE、SIP、隧道、TLS、同步 | `network.client.HttpClientFactory`、`network.server.Server`、`network.discovery.ServiceDiscovery` |
| `ai` | 331 | 对话、Agent、RAG、Embedding、图像/音频/视频生成、MCP、技能、规则、校准、探测 | `ai.chat.ChatClient`、`ai.agent.*`、`ai.rag.RagClient` |
| `task` | 176 | 调度、流程、管道、重试、冷却、去重、备份恢复、脚本 | `task.scheduler.TimeScheduler`、`task.flow.Flow`、`task.pipeline.*` |
| `concurrent` | 120 | 锁、限流、熔断、舱壁、批量合并、派发、消息队列、死信、线程流、结构化并发 | `concurrent.lock.LockProvider`、`concurrent.dispatcher.message.MessageQueueTemplate` |
| `objects` | 79 | 轻量 IoC：BeanDefinition、注册器、注入器、生命周期、事件、环境 | `objects.ObjectContext`、`objects.DefaultObjectContext` |
| `file` | 51 | 文件系统 SPI、读写构建器、归档、资源、文本抽取 | `file.FileSystem`、`file.impl.ZipFileSystem` |
| `converter` | 52 | 类型转换器定义与统一入口 | `converter.Converter` |
| `collection` | 43 | 增强集合：多值 Map、环形结构、位图、堆外存储、大小写不敏感 | `collection.MultiValueMap`、`collection.BitList` |
| `utils` | 45 | 静态工具类 | `utils.StringUtils`、`utils.MapUtils`、`utils.DigestUtils` |
| `export` | 30 | 数据导出与模板填充 SPI | `export.Documents`、`export.spi.DocumentGenerator` |
| `spi` | 30 | SPI 注解、条件、解析器、自动注入 | `spi.ServiceProvider`、`spi.annotations.Spi` |
| `scatter` | 31 | 无中心化对等网格：发现、节点、帧协议、TCP/UDP 传输 | `scatter.Scatter`、`scatter.ScatterBuilder` |
| `apm` | 27 | Otnl 可观测引擎 SPI 与 SkyWalking 对齐的模型 | `apm.OtnlEngine`、`apm.model.*` |
| `wal` | 21 | 预写日志：单文件/分片、checkpoint、回放、链式事务 | `wal.WalLog`、`wal.WalFactory` |
| `taskdistribution` | 24 | 分布式任务：manager/store/dispatcher/node/strategy | `taskdistribution.manager.TaskManager` |
| `storage` | 18 | 对象存储 SPI 与请求/结果模型、分片上传 | `storage.FileStorage`、`storage.MultipartStorage` |
| `vector` | 17 | 向量存储 SPI、距离算法、JUMP 加速 | `vector.VectorStorage`、`vector.VectorStorageBuilder` |
| `datasource` | 14 | 数据源 JOIN 策略、WAL 存储引擎 | `datasource.join.JoinStrategy`、`datasource.wal.WalStoreSystem` |
| `proxy` | 15 | 动态代理、方法拦截、注解切面 | `proxy.ProxyFactory`、`proxy.intercept.MethodIntercept` |
| `config` | 27 | 配置中心、加载器、解析器、配置源 | `config.parser.ConfigParser`、`config.source.*` |
| `condition` | 8 | 前置条件与候选资格判断：分支、异常分支、逐步求值、链路日志 | `condition.Precondition`、`condition.Step` |
| `constant` | 12 | 常量 | — |
| `exception` | 11 | 异常体系 | — |
| `function` | 11 | 安全函数式接口、`SafeOptional`、命名线程工厂 | `function.SafeOptional` |
| `codec` | 10 | 编解码 SPI（图像/视频） | `codec.Decoder`、`codec.VideoEncoder` |
| `serialize` | 9 | 序列化 SPI 与反序列化白名单策略 | `serialize.Serializer`、`serialize.DeserializationPolicy` |
| `base` | 8 | 校验分组、序列化/转换基础接口 | `base.Options`、`base.Serialization` |
| `host` | 8 | 主机指纹与不可变信息采集 | `host.HostIdentity`、`host.HostInfoProvider` |
| `image` | 7 | 图像处理管线与图像处理器 SPI | `image.ImageProcessors`、`image.ImageProcessor` |
| `sync` | 7 | 旧版同步模型（Input/Output/Sink）；新同步在 `datasync-starter` | `sync.Input`、`sync.Sink` |
| `tree` | 8 | B/B+ 树与二叉树互转 | `tree.TreeEngine`、`tree.BPlusTree` |
| `browser` | 14 | 浏览器引擎 SPI（CDP 实现） | `browser.BrowserEngine`、`browser.BrowserPage` |
| `nativeapi` | 14 | 原生库 SPI：FFmpeg、图像、文件搜索、SQLite、SMB、Nmap、RDP 等 | `nativeapi.NativeService`、`nativeapi.NativeServices` |
| `trace` | 2 | 分布式链路上下文 SPI | `trace.TraceContextProvider`、`trace.TraceContextSnapshot` |
| `language` | 6 | 拼音、分词 | `language.Pinyin`、`language.tokenizer.Tokenizer` |
| `service` | 6 | 本地/远程服务进程管理 | `service.ServiceBuilder`、`service.ServiceManager` |
| `value` | 6 | 值包装（懒加载、过期、数字） | `value.Value`、`value.LazyValue` |
| `io` | 6 | 归档/压缩流接口 | `io.ArchiveInputStream`、`io.CompressInputStream` |
| `annotation` | 5 | 通用注解 | — |
| `document` | 3 | 文档生成请求/结果 + Provider | `document.DocumentProvider` |
| `shmqueue` | 3 | 共享内存队列 | `shmqueue.ShmQueue` |
| `matcher` | 3 | Ant 风格路径匹配 | `matcher.MatcherUtils` |
| `probability` | 2 | 概率碰撞（布隆/计数） | `probability.ProbabilityCollision` |
| `pool` | 2 | 可池化对象 | `pool.PooledObjectClient` |
| `math` | 2 | 数据大小单位与解析 | `math.unit.size.SizeValue`、`math.unit.size.SizeUnit` |
| `mock` | 4 | Mock 环境与字符串生成 | `mock.MockString`、`mock.MockEnvironment` |
| `env` | 2 | CUDA 环境安装 | `env.CudaEnvLoader` |
| `content` | 2 | 通用内容上下文 | `content.ObjectContent` |
| `setting` | 1 | 全局设置注解 |
| `osgi` | 8 | 宿主与插件共享的 OSGi 契约，只依赖 JDK | `setting.GlobalSettingGroup` |
| `modules` | 1 | JPMS 模块导出 | `modules.ModuleLoader` |
| `expression` | 3 | 表达式解析 SPI | `expression.ExpressionResolver` |
| `reflection` | 2 | 反射工具 | `reflection.ReflectUtils` |
| `stream` | 1 | 流压缩 SPI | `stream.StreamCompressor` |
| `enums` | 1 | 业务动作枚举 | `enums.Action` |
| `application` | 1 | 应用入口辅助 | — |

---

## 3. 核心机制

### 3.1 SPI 服务发现

SPI 是整个模块的主干：**接口在本模块，实现在各 starter，按名字装配**。

#### 3.1.1 声明扩展

```java
package com.example;

import com.chua.common.support.spi.annotations.Extension;
import com.chua.common.support.spi.annotations.SpiOrder;

@Extension("mysql")
@SpiOrder(100)
public class MyFileSystem implements FileSystem {
    @Override public String getType() { return "mysql"; }
    @Override public ReadBuilder read(File file) { /* ... */ }
    @Override public WriteBuilder write(File file) { /* ... */ }
}
```

并在 `src/main/resources/META-INF/extensions/<接口全限定名>` 中登记：

```
mysql=com.example.MyFileSystem
```

> `@Spi` 也可直接标注在实现类上（`value` 为名称/别名数组，`order` 为优先级）；`@Extension` 是 4.0.0.42 之后更轻量的写法。`@SpiDefault`、`@SpiDescribe`、`@SpiParam`、`@ConditionalOnClass`、`@ConditionalOnProperty` 用于默认实现、描述、参数与条件加载。

#### 3.1.2 获取实现

```java
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.file.FileSystem;

ServiceProvider<FileSystem> provider = ServiceProvider.of(FileSystem.class);

FileSystem zip = provider.getExtension("zip");          // 按名字
FileSystem def = provider.getDefault();                 // 默认实现
List<FileSystem> all = provider.collect();              // 全部实例
Map<String, FileSystem> map = provider.list();          // 名称 → 实例
Set<String> names = provider.getExtensions();           // 全部名称
boolean has = provider.isSupport("zip");                // 是否存在

provider.register("my-impl", new MyFileSystem());       // 运行期注册
provider.forEach((name, fs) -> System.out.println(name));
```

`ServiceProvider` 的关键能力（均为接口上已验证的方法）：

| 方法 | 说明 |
| --- | --- |
| `of(Class)` / `of(Class, ClassLoader)` | 获取并提供缓存（弱引用缓存，避免类加载器泄漏） |
| `getExtension(String)` | 取单个实例，找不到返回 `null` |
| `getNewExtension(String, Object...)` / `getNewExtensions` | 每次新建（构造参数透传） |
| `getKeepExtension(uid, name, args)` / `closeKeepExtension(uid)` | 按 uid 复用并持有实例 |
| `collect()` / `collect(args)` | 收集所有实现 |
| `list()` / `mapping()` / `listType()` | 名称 → 实例 / 名称 → 类型 |
| `getExtensionFactory(name)` | 生成**按优先级自动降级**的代理：某个实现抛异常会切到下一个 |
| `getPriority()` / `getPriorityServiceDefinitions()` | 按 `@SpiOrder` 取最高优先级 |
| `register(...)` / `unregister(...)` | 运行期注册实现、定义或解析器 |
| `monitor(boolean)` | 开启调用监控 |

`FileSystem` 自带三个静态入口：

```java
FileSystem fs1 = FileSystem.create("zip");                       // 按 SPI 名
FileSystem fs2 = FileSystem.auto(new File("data.xlsx"));          // 按扩展名推断
ZipFileSystem fs3 = FileSystem.create("zip", ZipFileSystem.class); // 带类型，免强转
```

### 3.2 类型转换 Converter

统一入口 `com.chua.common.support.converter.Converter`，覆盖标量、集合、数组、枚举、日期、Bean、图片：

```java
import com.chua.common.support.converter.Converter;

Integer n   = Converter.convertIfNecessary("123", Integer.class);
int n2      = Converter.intOf("123", 0);
BigDecimal d= Converter.toBigDecimal("3.14");
LocalDate ld= Converter.parseLocalDate("2024-01-01", "yyyy-MM-dd");
Status st   = Converter.toEnum("ACTIVE", Status.class);

List<User> users = Converter.convertList(rows, User.class);
List<String> list = Converter.convertIfListNecessary(value, String.class);
Map<String, Object> map = Converter.convertIfMapNecessary(value, String.class, Object.class);

Converter.registerConverter(Money.class, v -> Money.of(v.toString()));  // 自定义
boolean ok = Converter.canConvert(String.class, Integer.class);
```

### 3.3 序列化

```java
import com.chua.common.support.serialize.DefaultSerializerProvider;
import com.chua.common.support.serialize.Serializer;
import com.chua.common.support.serialize.SerializerProvider;

SerializerProvider provider = new DefaultSerializerProvider();   // 默认走 JSON
Serializer<User> serializer = provider.getSerializer(User.class);

byte[] data = serializer.serialize(user);
User back = serializer.deserialize(data);
```

> `Serializer<T>` 的泛型上界是 `Serializable`，被序列化的类型需实现该接口。

安全侧：`DeserializationPolicy` 可插拔，内置 `DenyListDeserializationPolicy`（SPI key `denylist`），由 `DeserializationGuard` 在反序列化前做类名校验。

### 3.4 轻量 IoC 容器 ObjectContext

`com.chua.common.support.objects.ObjectContext` 对齐 Spring 的使用习惯，但不依赖 Spring。

```java
import com.chua.common.support.objects.DefaultObjectContext;
import com.chua.common.support.objects.ObjectContextConfig;

// createWithInitize() = 创建 + init()，拿到即可用
try (DefaultObjectContext context = DefaultObjectContext.createWithInitize()) {

    context.registerBean("myService", new MyService());          // 实例
    context.registerBean(MyService.class);                       // 类型（自动生成 BeanDefinition）
    context.scan("com.example.service");                         // 包扫描

    MyService s1 = context.getBean("myService", MyService.class);
    MyService s2 = context.getBeanOfType(MyService.class);
    Collection<MyService> all = context.getBeanOfTypeCollection(MyService.class);
    Map<String, Object> withAnno = context.getBeansWithAnnotation(Deprecated.class);

    context.autowire(existingObject);                            // 对已存在对象注入
    context.publish(new MyEvent());                              // 事件
}
```

创建容器有三个等价入口：

| 方法 | 行为 |
| --- | --- |
| `new DefaultObjectContext()` | 只创建，不初始化；需要时再 `init()` |
| `DefaultObjectContext.create()` | 创建后立即 `init()`（默认配置） |
| `DefaultObjectContext.createWithInitize()` | 与 `create()` 相同，方法名显式表达「创建即可用」 |
| `DefaultObjectContext.createWithInitize(config)` | 创建后立即用指定配置 `init(config)` |

> `init()` 会创建注册中心、执行包扫描（`ObjectContextConfig.shouldScan()`）并给所有 BeanDefinition 挂上容器回调；重复调用没有额外收益。

体系结构（与源码注释一致）：

```
Class 来源（SPI / 注解扫描 / registerBean / scan）
      → BeanDefinitionGenerator → BeanDefinition
      → BeanDefinitionRegister（name→register、type→names 缓存）
      → createInstance()（ServiceInjector / ConfigInjector / Lifecycle）
      → getBean() / getBeanOfType()
```

扩展点（均可 SPI 替换）：`BeanDefinitionGenerator`、`BeanDefinitionRegister`、`BeanConstructorResolver`、`BeanDefinitionServiceInjector`、`BeanDefinitionConfigInjector`、`BeanDefinitionMethodInjector`、`BeanDefinitionLifecycle`、`BeanScopeDetector`、`ConfigValueExpressionResolver`。

### 3.5 配置解析与属性源

`ConfigParser` 把 properties / properties-xml / xml / json / jsonl / ini / dotenv 解析成统一的 `PropertySource`（yaml / toml 由 `utils-support-filesystem-starter` 提供）；`PropertySource` 则负责**键名归一化**与**类型化读取**。格式 × SPI 名 × 取值形态 × 已知边界见 [`docs/CONFIG-FORMATS.md`](docs/CONFIG-FORMATS.md)。

```java
import com.chua.common.support.config.parser.ConfigParser;
import com.chua.common.support.config.source.PropertySource;
import com.chua.common.support.spi.ServiceProvider;

ConfigParser parser = ServiceProvider.of(ConfigParser.class).getExtension("properties");
try (InputStream in = Files.newInputStream(Path.of("app.properties"))) {
    PropertySource cfg = parser.parse("app.properties", in);

    String host = cfg.getString("server.host", "0.0.0.0");
    Integer port = cfg.getInteger("server.port", 8080);
    Boolean ssl  = cfg.getBoolean("server.ssl", false);
    List<String> hosts = cfg.getList("cluster.hosts");
    Map<String, Object> all = cfg.toMap();
}
```

| 能力 | 说明 |
| --- | --- |
| 键名变体 | `server.port` / `SERVER_PORT` / `server-port` / `serverPort` / `list[0]` 均可命中 |
| 类型读取 | `getString` / `getInteger` / `getLong` / `getDouble` / `getBoolean` / `getBigDecimal` / `getBigInteger` / `getList` |
| 默认值 | 每个读取方法都有带 `defaultValue` 的重载 |
| 多源合并 | `MutiPropertySource`、`PropertiesMutiPropertySource` |
| 内置源 | `MapPropertySource`、`PropertiesPropertySource`、`SystemPropertySource`、`SystemEnvironmentPropertySource` |
| 优先级 | `getPriority()`，多源合并时按优先级取值 |
| 保存/绑定 | `config.loader.ConfigSaveOrLoader`、`ConfigValueBinding` |
| 配置中心 | `config.center.ConfigCenter` + `ConfigListener`（Nacos/Apollo 等由对应 starter 实现） |

---

## 4. 基础工具（utils 包）

> 全部位于 `com.chua.common.support.utils`。以下方法名均与源码一致。

### 4.1 StringUtils

```java
import com.chua.common.support.utils.StringUtils;

StringUtils.isEmpty(null);              // true
StringUtils.isBlank("  ");              // true
StringUtils.isNotBlank("x");            // true

StringUtils.sub("hello world", 0, 5);   // "hello"（左闭右开）
StringUtils.subPre("a/b/c", 3);         // "a/b"
StringUtils.subSuf("a/b/c", 2);         // "/b/c"
StringUtils.subBefore("a.b.c", ".", true);   // "a.b"（最后一个分隔符之前）
StringUtils.subAfter("a.b.c", ".", false);   // "b.c"

StringUtils.leftPad("123", 5, '0');     // "00123"
StringUtils.rightPad("123", 5, '0');    // "12300"
StringUtils.repeat('*', 5);             // "*****"
StringUtils.repeat("ab", "-", 3);       // "ab-ab-ab"

StringUtils.format("你好 {}", "世界");   // 支持 {} 与格式化说明符
StringUtils.defaultString(null, "x");   // "x"
StringUtils.removePrefix("prefix-a", "prefix-");  // "a"
StringUtils.tokenizeToStringArray("a,b;c", ",;"); // [a, b, c]
StringUtils.escapeHtml("<a>");          // "&lt;a&gt;"
```

常用还有：`trimToEmpty` / `trimToNull` / `trimWhitespace` / `trimAllWhitespace`、`startWith` / `endWith`（含 `IgnoreCase` 版本）、`indexOf`、`padding`、`utf8Str`、`str(byte[], Charset)`。

### 4.2 MapUtils

```java
import com.chua.common.support.utils.MapUtils;

Map<String, Object> flat = MapUtils.flattenMap(nested);   // {"user.name": "张三"}
String name  = MapUtils.getString(map, "name", "默认值");
int count    = MapUtils.getIntValue(map, "count", 0);
boolean on   = MapUtils.getBoolean(map, "enabled", false);
List<X> list = MapUtils.getList(map, "items");
Map<K,V> sub = MapUtils.getMap(map, "config");
T typed      = MapUtils.getType(map, "payload", T.class);
Properties p = MapUtils.asProp(map);
```

另有 `merge(Map...)`、`putAll(Map...)`、`getFirstValue`、`getComputeIfAbsent`、`asMap("a=1,b=2", ',', '=')`。

### 4.3 CollectionUtils

```java
import com.chua.common.support.utils.CollectionUtils;

CollectionUtils.isEmpty(null);              // true
CollectionUtils.isEmpty(map);               // 支持 Map / 数组 / Iterable
CollectionUtils.size(list);

List<List<T>> batches = CollectionUtils.averageAssign(largeList, 100);  // 均分 N 份
CollectionUtils.page(list, 100, batch -> handle(batch));                // 按页消费
List<T> page = CollectionUtils.page(1, 20, list);                       // 第 1 页，每页 20

List<T> diff = CollectionUtils.subtractToList(a, b);   // 差集
T first = CollectionUtils.findFirst(list, null);
T last  = CollectionUtils.findLast(list);
List<T> sub = CollectionUtils.sub(list, 0, 10);
Map<R, T>   byId    = CollectionUtils.convertMap(list, User::getId);
Map<R, List<T>> group = CollectionUtils.convertMaps(list, User::getDept);
List<T> descartes = CollectionUtils.descartes(a, b);   // 笛卡尔积
```

> 注意：本模块**没有** `union` / `intersection` 方法，集合运算请用 `subtractToList`（差集）或 JDK `Stream`。

### 4.4 ArrayUtils

```java
import com.chua.common.support.utils.ArrayUtils;

ArrayUtils.isEmpty(arr);  ArrayUtils.isNotEmpty(arr);  ArrayUtils.hasNull(a, b);
ArrayUtils.contains(arr, "a");  ArrayUtils.containsIgnoreCase(arr, "A");
String[] merged = ArrayUtils.merge(arr1, "c");
String[] unique = ArrayUtils.mergeOfDistince(arr1, "c");
String[] added  = ArrayUtils.addLastElement(arr, "z");
String[] asStr  = ArrayUtils.toArrayString(list, String::valueOf);
byte[]   bytes  = ArrayUtils.transToByteArray(list);
```

### 4.5 ClassUtils

```java
import com.chua.common.support.utils.ClassUtils;

ClassUtils.isPresent("com.example.Foo");
Class<?> c = ClassUtils.forName("com.example.Foo");
User u = ClassUtils.forObject(User.class, "张三", 25);   // 按构造参数匹配

List<Field>  fields  = ClassUtils.getFields(User.class);
List<Method> methods = ClassUtils.getMethods(user);
Field f = ClassUtils.findField(User.class, "id");

ClassUtils.isPrimitive(int.class);
ClassUtils.isJavaType(String.class);
ClassUtils.getClassPath();
ClassUtils.registerClassLoader(loader);   // 显式托管，避免泄漏
```

构造失败时可通过 `consumeLastInstantiationFailure()` 取最近一次失败原因（`NewInstanceFailure`）。

### 4.6 FileUtils / IoUtils

```java
import com.chua.common.support.utils.FileUtils;
import com.chua.common.support.utils.IoUtils;

FileUtils.getExtension("a.tar.gz");      // "gz"
FileUtils.getBaseName("/x/a.txt");       // "a"
FileUtils.removeExtension("a.txt");      // "a"
FileUtils.readableFileSize(1048576);     // "1 MB"
FileUtils.normalize("a", "b", "c.txt");  // "a/b/c.txt"
FileUtils.mkParentDirs(file);
FileUtils.deleteQuietly(dir);

byte[] bytes = IoUtils.asBytes(file);            // 也支持 URL / Path / InputStream
String text  = IoUtils.asString(inputStream, StandardCharsets.UTF_8);
IoUtils.copy(input, output);
IoUtils.copyLarge(reader, writer);
IoUtils.closeQuietly(stream);
```

> 本模块的 `FileUtils` **只做路径/命名/大小/删除**这类轻量操作，没有 `readFileToString` / `writeStringToFile`；读写请用 `IoUtils` 或 `FileSystem`。

### 4.7 DigestUtils

```java
import com.chua.common.support.utils.DigestUtils;

DigestUtils.md5("abc");
DigestUtils.md5Hex("abc");
DigestUtils.sha256("abc");
DigestUtils.sha512("abc");
DigestUtils.sm3("abc");
DigestUtils.hmacSha256("data", "secret");
byte[] raw = DigestUtils.hash("SHA-256", "abc");

DigestUtils.hash(byte[] data);       // 默认 SHA-256
DigestUtils.md2 / sha1 / sha224 / sha384 ...
```

算法常量齐全：MD2/MD5、SHA-1/224/256/384/512、SHA-512/224、SHA-512/256、SHA3-224/256/384/512、SHAKE128/256（任意长度需类路径含 BouncyCastle）、SM2/SM3/SM4、AES/DES/3DES、CRC32/Adler32、HmacMD5/HmacSHA1/HmacSHA224/HmacSHA256/HmacSHA384/HmacSHA512/HmacSHA512-224/HmacSHA512-256/HmacSHA3-224/HmacSHA3-256/HmacSHA3-384/HmacSHA3-512（HmacSM3 需 BC）、PBKDF2 五档（SHA1/SHA224/SHA256/SHA384/SHA512，经 `Pbkdf2KeyDeriver.create(算法名)` 取）。

### 4.8 IdUtils

```java
import com.chua.common.support.utils.IdUtils;

IdUtils.uuid();             // 标准 UUID
IdUtils.uuidv7();           // UUID v7（时间有序）
IdUtils.simpleUuid();       // 无连字符
IdUtils.fastUuid();         // 无连字符、更快
IdUtils.timeId();
IdUtils.createSnowflakeId();
IdUtils.createDailySequenceId("ORD");   // ORD202601010001
IdUtils.createDeviceCode("CAM");
IdUtils.createDataFinger();             // 内容指纹
IdUtils.isSameData(a, b);
```

### 4.9 BufferedImageUtils

`java.awt` 图像处理（不是第三方图像库）：

```java
import com.chua.common.support.utils.BufferedImageUtils;

BufferedImage img = BufferedImageUtils.toBufferedImage(file);   // 也支持 byte[]/URL/Path/Stream
BufferedImage small = BufferedImageUtils.scaleImage(img, 200, 150);
BufferedImage crop  = BufferedImageUtils.cropImage(options);    // CropImageOptions
BufferedImage rot   = BufferedImageUtils.rotate(img, 90);
BufferedImage gray  = BufferedImageUtils.grayImage(img);
BufferedImage blur  = BufferedImageUtils.blurImage(img, 3f);
BufferedImage mark  = BufferedImageUtils.addTextWatermark(img, "© chua");
BufferedImage[] gif  = BufferedImageUtils.readGifFrames(file);
BufferedImageUtils.writeGif(frames, 100, out);
BufferedImageUtils.writeToFile(img, "png", file);
```

### 4.10 其它工具速查

| 类 | 能力 |
| --- | --- |
| `NumberUtils` | 加减乘除（自动 BigDecimal）、四舍五入、`isNumber`/`isInteger`、中文数字、方差/标准差 |
| `DateUtils` | `Date`/`LocalDate*`/`Instant`/`ZonedDateTime` 互转，`format`/`parseDateSafe`、周/月首末天 |
| `BeanUtils` | `copyProperties`（含忽略字段、Map↔Bean）、`copyPropertiesList`、`objectToMap` |
| `TreeUtils` | `build` 列表转树、`findNode`/`findById`、`getParents`/`getDepth`、`flatten` |
| `Validator` | 手机号、邮箱、身份证、IP、URL、纯数字/字母、含中文 |
| `UrlUtils` | URL 编解码、路径规范化、`SimpleUrlEncoder` |
| `SystemUtils` | 主机指纹：`uniqueId()`、`verifyId()`、`hostFacts()` |
| `RandomUtils` / `ThreadUtils` / `MathUtils` / `ByteUtils` / `CharUtils` / `BitUtils` | 随机、线程池底层工厂与等待、数学、字节/字符/位操作（**业务侧创建线程请用 `ThreadFlow`**，见 §5.2） |
| `PrivacyUtils` / `SignUtils` / `PageUtils` / `MediaTypeUtils` | 脱敏、签名、分页、MIME 推断 |
| `GzipBombUtils` | GZIP 炸弹检测 |

---

## 5. 集合与并发

### 5.1 集合增强（`collection`）

| 类型 | 说明 |
| --- | --- |
| `MultiValueMap` / `MultiLinkedValueMap` | 一键多值 |
| `CaseInsensitiveMap`（`lang.bean` 侧）/ `FlatMap` / `FlatHashMap` | 大小写不敏感、扁平化 |
| `ConcurrentReferenceHashMap` | 软/弱引用，防内存泄漏（SPI 缓存即用此实现） |
| `CircularArrayList` / `CircularQueue` / `CircularLinkedSet` | 环形结构 |
| `BitList` / `IntList` / `LongList` | 原始类型列表 |
| `SortedArrayList` / `SortedList` | 有序列表 |
| `BoundedCollection` / `OverflowPolicy` | 有界集合与溢出策略 |
| `BoundedRecordList` | 定长「最近 N 条」记录窗口：线程安全追加、原子返回被淘汰项、`tail(n)`/`snapshot()` 不可变快照 |
| `DataStore` / `OnHeapDataStore` / `OffHeapDataStore` | 堆内/堆外数据存储 |
| `Multiset` | 计数集合 |
| `collection.wrap.Wraps` | 统一集合创建入口，底层可切 Eclipse Collections（`CollectionBackend` SPI） |

```java
import com.chua.common.support.collection.BoundedRecordList;
import com.chua.common.support.collection.MultiValueMap;
import com.chua.common.support.collection.MultiLinkedValueMap;
import com.chua.common.support.collection.ConcurrentReferenceHashMap;
import com.chua.common.support.collection.wrap.Wraps;

// 一键多值
MultiValueMap<String, String> tags = new MultiLinkedValueMap<>();
tags.add("tag", "a");
tags.add("tag", "b");
tags.get("tag");          // [a, b]
tags.getFirst("tag");     // a
tags.toSingleValueMap();  // 取每个 key 的第一个值

// 定长「最近 N 条」记录窗口（线程安全追加 + 不可变快照）
BoundedRecordList<String> history = new BoundedRecordList<>(3);
history.add("a");
history.add("b");
history.add("c");
String evicted = history.add("d"); // 容量满，淘汰并返回 "a"
history.tail(2);                   // [c, d]
history.snapshot();                // [b, c, d]

// 弱引用缓存（SPI 缓存同款）
Map<String, Object> cache = new ConcurrentReferenceHashMap<>(256);

// 统一创建入口（后端可切换）
List<String> list = Wraps.list();
Map<String, Object> map = Wraps.map();
```

### 5.2 并发（`concurrent`）

| 子包 | 能力 |
| --- | --- |
| `lock` | `LockProvider` SPI：`semaphore`、`circular`，另有文件锁 / 对象锁 |
| `rate` | `RateLimiter`，Guava 实现（SPI `guava`） |
| `circuitbreaker` / `circuit` | 熔断器与判定器，内存实现 |
| `bulkhead` | 舱壁隔离 |
| `collapse` | 请求合并 |
| `dispatcher` | 统一缓冲派发（`DispatcherProvider` SPI）+ 消息队列模板与死信（见 5.4） |
| `queue` | 并发队列封装 |
| `threadflow` / `structured` | 线程流与结构化并发 |
| `timeout` / `backoff` | 超时与退避策略 |
| `offset` | `OffsetStore`（文件实现），用于断点消费 |
| `pool` | `pool.PooledObjectClient`、`concurrent.pool` 连接池 |

```java
import com.chua.common.support.concurrent.lock.LockProvider;
import com.chua.common.support.spi.ServiceProvider;

LockProvider lock = ServiceProvider.of(LockProvider.class).getExtension("semaphore");
```

限流与熔断：

```java
import com.chua.common.support.concurrent.rate.RateLimiterFlow;
import com.chua.common.support.concurrent.circuit.CircuitBreaker;
import java.util.concurrent.TimeUnit;

// 限流：100 QPS，拿不到许可时走降级
RateLimiterFlow.of("api", 100.0)
        .timeout(500, TimeUnit.MILLISECONDS)
        .fallback(() -> "busy")
        .execute(() -> doSomething());

// 表达式熔断/规则判定
boolean allow = CircuitBreaker.evaluate("age > 18 AND status == 'active'",
        Map.of("age", 25, "status", "active"));
```

| 组件 | 说明 |
| --- | --- |
| `RateLimiterFlow` | 限流门面：`tryAcquire`、`timeout`、`fallback`、`execute` |
| `CircuitBreaker` | 表达式驱动的断路器（B-Tree 遍历 + 短路 + 异常保守断路） |
| `circuitbreaker.*` | 统计型断路器 Provider（失败率/慢调用） |
| `BulkheadFlow` | 舱壁隔离（信号量） |
| `CollapseFlow` | 请求合并（同一 key 的并发请求合并为一次）；`collapse` SPI 默认实现（`concurrent.collapse.provider.DefaultCollapseExecutor`，CAS 单收集者 + 虚拟线程）随本模块提供 |
| `StructuredConcurrencyFlow` | **兼容层**：旧失败策略门面，内部已委托 `ThreadScope`；新代码直接用 `ThreadFlow` 作用域 |
| `ThreadFlow` | **线程/线程池/线程作用域统一链式门面**：默认异步 `execute()`、同步 `executeSync()`、池化 `pool()`、批量装配 `forEach/map/addTasks/addCallables`、失败重试 `retry`（见 5.2.1） |
| `ThreadFlowTask` | 异步执行句柄：`onXxx`、`await()`、`awaitQuietly()`、`result()`、`cancel()`、`summary()` |
| `ThreadPool` / `ThreadPoolBuilder` / `ThreadPoolType` / `ThreadPoolStats` | 池化对象（`execute`/`executeSync`/`batch`/`resize`/`stats`）与构建器（类型/线程数/队列/回收/守护/亲和/策略/超时/汇总） |
| `ThreadScope` / `ThreadScopeProvider` | 作用域契约与 SPI：`jdk25`（JDK25 内置 `StructuredTaskScope`）/ `self`（虚拟线程+Future），按运行时版本自动切换 |
| `ThreadStrategy` / `ThreadStrategySupport` | **九档策略**（全部成功/任一成功/有失败即失败/N 成功/N 失败/全部跑完/多数决/成功百分比/首个完成）与统一判定 |
| `ThreadFlowListener` | 六段生命周期回调契约（`ThreadFlow` 上直接用 `onXxx`，无需实现该接口） |
| `CpuAffinityProvider` / `ThreadAffinityProvider` | CPU 亲和双 SPI：配置（`sysprop`，`-Dchua.threadflow.cpus`）与能力（`openhft`，实现在 `utils-support-affinity-starter`） |

#### 5.2.1 线程创建与作用域统一用 `ThreadFlow`

```java
import com.chua.common.support.concurrent.threadflow.*;
import java.util.concurrent.TimeUnit;

// ① 默认异步：execute 立即返回句柄，onXxx 观察过程，await 收口
ThreadFlowTask task = ThreadFlow.of("batch")
        .executorType(ThreadExecutorType.VIRTUAL)     // PLATFORM / VIRTUAL / REACTIVE / SYNC
        .strategy(ThreadStrategy.MAJORITY)            // 九档策略任选
        .timeout(3, TimeUnit.SECONDS)                 // 单任务取结果超时
        .maxConcurrent(4)                             // 并发上限
        .aggregate((a, b) -> (Integer) a + (Integer) b)   // 数据汇总（beta）
        .addCallable(() -> 1)
        .addCallable(() -> 2)
        .execute();
task.onNext((i, r) -> System.out.println("第 " + i + " 个完成: " + r))
    .onError((i, e) -> System.out.println("第 " + i + " 个失败: " + e))
    .onComplete(res -> System.out.println("整体: " + res.isSuccess() + " 汇总: " + res.getSummary()));
ThreadFlowResult<Object> result = task.await();        // 或 await(3, TimeUnit.SECONDS) / task.cancel()

// ② 同步：直接拿结果
ThreadFlowResult<Object> sync = ThreadFlow.of("batch2")
        .strategy(ThreadStrategy.SUCCESS_PERCENT).threshold(80)
        .addCallable(() -> "a")
        .executeSync();

// ③ 池化构建器：链式配置各种参数
try (ThreadPool pool = ThreadFlow.of("svc").pool()
        .type(ThreadPoolType.FIXED)                   // FIXED / CACHED / VIRTUAL / SINGLE / SCHEDULED / FORK_JOIN
        .coreSize(8).maxSize(16).queueCapacity(2000)
        .keepAlive(60, TimeUnit.SECONDS)
        .daemon(true)
        .cpus(0, 2).affinity(true)                    // 亲和作用于每次执行
        .strategy(ThreadStrategy.ALL_SUCCESS)
        .timeout(5, TimeUnit.SECONDS)
        .build()) {
    pool.execute(() -> { });                          // 默认异步，返回 ThreadFlowTask
    pool.executeSync(() -> { });                      // 同步，返回 ThreadFlowResult
    pool.batch().addCallable(() -> "x").executeSync();// 绑定本池的完整 ThreadFlow
    ThreadPoolStats s = pool.stats();                 // 名称/形态/线程数/活跃/队列/完成数/关闭态
    pool.resize(16, 32);                              // 运行时扩容（ThreadPoolExecutor）
}

// ④ 直接创建：池与线程
var rawPool = ThreadFlow.of("worker").poolSize(4).daemon(true).buildPool();
var t = ThreadFlow.of("bg").daemon(true).startThread(() -> { });

// ⑤ 线程作用域（结构化并发）：未指定实现时按 JDK 版本自动切换
try (ThreadScope scope = ThreadFlow.of("scope")
        .strategy(ThreadStrategy.ALL_SUCCESS)
        .openScope()) {                               // 显式指定用 scopeType("jdk25") / scope("self")
    var f1 = scope.fork(() -> "x");
    scope.fork(() -> "y");
    ThreadFlowResult<Object> joined = scope.join();
}

// ⑥ CPU 亲和：仅平台线程任务帧内生效；未显式指定时读 -Dchua.threadflow.cpus
ThreadFlow.of("pinned").executorType(ThreadExecutorType.PLATFORM).cpus(0, 2)
        .addTask(() -> { }).executeSync();

// ⑦ 批量装配 + 重试：集合逐元素并行、失败原地重试
ThreadFlowResult<Object> batch = ThreadFlow.of("bulk")
        .retry(2).retryDelay(50, TimeUnit.MILLISECONDS)
        .forEach(List.of("a", "b"), item -> handle(item))     // 每元素一个任务
        .map(List.of(1, 2, 3), v -> v * 2)                    // 每元素一个 Callable
        .addTasks(List.of(() -> { }))                         // 批量 Runnable
        .addCallables(List.of(() -> "x"))                     // 批量 Callable
        .executeSync();

// ⑧ 异步收口三态：await（抛异常）/ awaitQuietly（吞异常）/ result（非阻塞）
ThreadFlowTask quietTask = ThreadFlow.of("q").addCallable(() -> "v").execute();
ThreadFlowResult<Object> maybe = quietTask.awaitQuietly();    // 失败/取消时返回 null，不抛异常

// ⑨ 双级超时 + 链路透传
ThreadFlow.of("deadline")
        .timeout(200, TimeUnit.MILLISECONDS)              // 单任务取结果超时：到点中断该任务本身
        .overallTimeout(2, TimeUnit.SECONDS)              // 整体超时：到点取消剩余任务，超时计失败
        .trace(true)                                      // 透传提交线程 traceId（未装追踪模块时零行为）
        .addCallable(() -> work())
        .executeSync();
```

**策略九档**：`ALL_SUCCESS` 全部成功、`ANY_SUCCESS` 任一成功、`ANY_FAIL` 有失败即失败、`N_SUCCESS`/`N_FAIL` 达个数阈值、
`ALL_DONE` 全部跑完不取消、`MAJORITY` 过半成功、`SUCCESS_PERCENT` 达百分比（`threshold(80)` 表示 80%）、
`FIRST_COMPLETED` 首个完成决定成败。

**口径**：业务代码不要直调 `Executors.*` / `new Thread(...)`；`ThreadUtils` 只作底层工厂。亲和绑定需要引入
`utils-support-affinity-starter`（第三方 OpenHFT/JNA，Windows/Linux/OSX/Solaris），未引入时自动降级为不绑核。

### 5.3 对象池与连接池（`concurrent.pool`）

```java
import com.chua.common.support.concurrent.pool.ConnectionPool;

try (ConnectionPool pool = ConnectionPool.builder()
        .url("jdbc:mysql://127.0.0.1:3306/demo")
        .username("root")
        .password("123456")
        .maxTotal(20)
        .maxIdle(8)
        .minIdle(2)
        .borrowTimeoutMillis(3_000)
        .validationQuery("SELECT 1")
        .testOnBorrow(true)
        .build()) {

    try (Connection conn = pool.borrow()) {
        // 使用连接；关闭时归还
    }
    pool.getStats();

    // 或使用守卫自动归还任意对象
    try (var guard = pool.guard()) {
        Connection c = guard.get();
    }
}
```

`GenericObjectPool` + `ObjectPoolConfig` + `ObjectFactory` 提供通用对象池：`borrow` / `returnObject` / `invalidateObject` / `guard`，含空闲回收、耗尽/超时异常（`PoolExhaustedException`、`PoolTimeoutException`）。

### 5.4 消息队列模板与死信（`concurrent.dispatcher.message`）

队列语义已下沉到 common：`MessageQueueTemplate` 是统一门面，`DispatcherTemplate` 把实际投递交给已有的 `DispatcherProvider`（`memory` / `event-bean` / `redis-bean` / `kafka` / `rabbitmq` / `mqtt` / `nats` …），**不再维护第二套 Provider SPI**。

```java
import com.chua.common.support.concurrent.dispatcher.DispatcherProvider;
import com.chua.common.support.concurrent.dispatcher.message.DispatcherTemplate;
import com.chua.common.support.concurrent.dispatcher.message.SendResult;
import com.chua.common.support.spi.ServiceProvider;

import java.time.Duration;

DispatcherProvider provider = ServiceProvider.of(DispatcherProvider.class).getExtension("memory");
try (DispatcherTemplate queue = new DispatcherTemplate(provider, "memory", false, 1)) {
    SendResult sent = queue.send("orders", "created");          // 同步发送
    queue.sendDelayed("orders", "remind", Duration.ofSeconds(5)); // 延迟投递

    queue.subscribe("orders", (message, ack) -> {
        try {
            handle(message);          // message.getPayloadAsString() / getPayload(Class)
            ack.acknowledge();        // autoAck=false 时必须显式确认
        } catch (Exception e) {
            ack.nack(true);           // 拒绝并重新入队
        }
    }, false);
}
```

| 组件 | 作用 |
| --- | --- |
| `Message` | 目的地、payload（`byte[]`/对象）、headers、messageId、timestamp、type、group 与确认句柄 |
| `send` / `sendAsync` / `sendDelayed` | 同步、虚拟线程异步与延迟投递；关闭后返回失败 `SendResult` |
| `subscribe(..., autoAck)` | `autoAck=true` 自动确认；`false` 时由处理器调用 `acknowledge()` / `nack(requeue)` |
| `MessageFilter` | 处理前过滤（去重/校验/丢弃），`filter=false` 即拒绝；内置 `DuplicateMessageFilter` |
| `MessageConverter` | 发送/接收内容转换；内置 `GzipMessageConverter` |
| `MessageInterceptor` | `beforeSend` / `afterSend` / `beforeReceive` / `afterReceive` / `onError`；内置日志、指标与链路追踪拦截器 |
| `MessageRouter` / `TenantBasedMessageRouter` | 按消息内容或租户改投目的地；`supports` + `getOrder` 决定优先级 |
| `MessageRateLimiter` / `SemaphoreMessageRateLimiter` | 消费限流；`MessagePriorityComparator` 按优先级排序；`MessageBatchProcessor` 批量处理 |
| `RetryPolicy` | `maxRetries` / `initialDelay` / `maxDelay` / `multiplier` / `enableDeadLetter` / `deadLetterSuffix`，指数退避计算 |
| `MessageQueueTemplates` | 多实例注册表：同一宿主可同时启用 `memory` / `redis-bean` / `kafka` 等；首个注册为默认，`send(instance, ...)` 指定实例、`sendAll(...)` 广播、`close()` 逐个关闭 |

```java
MessageQueueTemplates templates = new MessageQueueTemplates()
        .register("local", localQueue)
        .register("redis", redisQueue)
        .defaultName("local");                 // 不指定时首个注册的实例为默认
templates.send("redis", "orders", "created");
templates.sendAll("audit", "event");       // 按注册顺序返回每个实例的 SendResult
```

#### 分发确认（broker ack）

`concurrent.dispatcher.DispatchAcknowledgment` 把 broker 的 ack / nack 语义透传给业务订阅方法，只有 `ack()` 与 `nack(requeue)` 两个动作；`AUTO` 是空操作实现，代表「消费即完成」。

```java
import com.chua.common.support.concurrent.dispatcher.DispatchAcknowledgment;
import com.chua.common.support.concurrent.dispatcher.Subscribe;

@Subscribe(topic = "orders")
public void onOrder(String body, DispatchAcknowledgment ack) {
    try {
        handle(body);
        ack.ack();                 // 提交位点 / basicAck
    } catch (Exception e) {
        ack.nack(true);            // 回退位点重投 / basicNack(requeue=true)
    }
}
```

- **形参决定是否透传**：`DispatcherDefinition` 构造时检查第二个形参是否为 `DispatchAcknowledgment`（`isAckAware()`）；不是则调用完方法后自动 `ack()`，保持旧的「消费即完成」语义。
- **分发器提供真实句柄**：kafka（`KafkaDispatcherProvider`）关闭自动提交时同步提交位点、`nack` 回退到当前位点；rabbitmq（`RabbitmqDispatcherProvider`）直接转 `basicAck` / `basicNack(deliveryTag, false, requeue)`。两者都经 `dispatchAck(body, ack)` 调用。
- **无 broker 语义的传输**（memory / event-bean / redis 等）传 `AUTO`：确认是空操作；`nack(true)` 且 `AUTO` 时由 `DispatcherTemplate` 用 `provider.publish(destination, message)` 重新投递当前消息，`nack(false)` 则丢弃。
- **`DispatcherTemplate` 聚合多处理器结果**：同一目的地有多个订阅时，`DeliveryAcknowledgment` 按订阅者数量计数，等全部处理器结算后才统一 `ack` / `nack`；任一处理器 `nack` 就整条拒绝，避免同一消息被部分确认。

#### 死信

`DeadLetterTemplate` 包装任意 `MessageQueueTemplate`，用 `subscribeWithRetry` 消费：处理异常按 `DeadLetterConfig`（`maxRetries=3`、`retryDelay=5s`、`maxRetryDelay=5m`、`exponentialBackoff=true`、`backoffMultiplier=2.0`）延迟重试；失败计数达到上限后转投 `dlq:<destination>`，并写入 `X-Retry-Count`、`X-Original-Destination`、`X-Failure-Reason`、`X-Failure-Time`、`X-Original-Message-Id` 等头。

```java
DeadLetterTemplate dlq = new DeadLetterTemplate(queue, new DeadLetterTemplate.DeadLetterConfig());
dlq.subscribeWithRetry("orders", (message, ack) -> handle(message));

// 死信门户：默认 InMemoryDeadLetterStore，可注册 Jdbc/Redis 实现替换
DeadLetterPortal.list(0, 20).forEach(record -> System.out.println(record.id()));
DeadLetterPortal.replay(DeadLetterPortal.list(0, 1).getFirst().id(), queue);
```

> `DeadLetterPortal` 的 `list` / `find` / `count` / `purge` / `clear` / `replay` 只依赖 `DeadLetterStore`；默认内存存储满足单机查看与重放，跨重启持久化需通过 `DeadLetterPortal.register(store)` 注入实现。重试消息会先确认原消息，死信发送失败时不确认原消息，避免消息丢失。

---

## 6. 文件、归档与存储

### 6.1 文件系统 SPI（`file`）

内置实现（`META-INF/extensions/...FileSystem`）：

| key | 实现 | 说明 |
| --- | --- | --- |
| `csv` | `CsvFileSystem` | CSV/TSV 读写 |
| `json` | `JsonFileSystem` | JSON / JSON5 |
| `xml` | `XmlFileSystem` | XML |
| `txt` | `TxtFileSystem` | 纯文本 |
| `zip` / `archive` | `ZipFileSystem` | ZIP，支持分卷 |
| `tar` | `TarFileSystem` | TAR，支持 gz 与分卷 |

外部模块补充：`zip4j`（密码+分卷）、`7z`、`yaml`、`excel`、`pdf`、`word` 等，见 `utils-support-filesystem-starter`。

```java
FileSystem zip = FileSystem.create("zip");

zip.write(new File("out.zip"))
   .addFile("a.txt", bytes)
   .addDirectory(new File("./assets"), "")
   .finish();

zip.read(new File("out.zip"))
   .extractAll(new File("./out"));
```

`ReadBuilder` / `WriteBuilder` 是统一读写 DSL；`FileSystem.auto(file)` 按扩展名推断实现。

### 6.2 归档与压缩流（`io`）

`ArchiveInputStream` / `ArchiveEntry` / `CompressInputStream` / `CompressArchiveOutputStream` 等接口由各格式实现，供下载解压与文件系统复用；`stream.StreamCompressor` 提供流式压缩 SPI。

### 6.3 对象存储（`storage`）

```java
import com.chua.common.support.storage.FileStorage;
import com.chua.common.support.storage.request.*;
import com.chua.common.support.storage.setting.BucketSetting;

BucketSetting setting = new BucketSetting();
FileStorage storage = FileStorage.createStorage("s3", setting);

storage.putObject(PutObjectRequest.of(new File("a.png"), "dir/a.png"));
GetObjectResult got = storage.getObject("dir/a.png");
boolean exists = storage.existObject(
        ExistObjectRequest.builder().fileName("a.png").filePath("dir").build()).isExists();
ListObjectResult list = storage.listObject(
        ListObjectRequest.builder().filePath("dir").limit(100).build());
storage.deleteObject("dir/a.png");
```

`supportsRange()` 表示实现是否原生支持 `offset/length`；`createMultipartStorage()` 返回分片上传能力。

### 6.4 WAL（`wal`）

预写日志，三种分片形态共用 `WalLog` 契约：

```java
import com.chua.common.support.wal.*;

try (WalLog wal = WalFactory.open(WalConfig.builder()
        .walDir(Path.of("./wal"))
        .namespace("orders")
        .impl(WalConfig.WalImpl.SEGMENT)
        .syncOnWrite(true)
        .maxSegmentBytes(64L * 1024 * 1024)
        .build())) {

    long lsn = wal.append((byte) 1, payload);           // byte op + payload
    wal.appendChain(chain -> {                          // 链式事务：回调内追加，返回后统一刷盘
        chain.add((byte) 1, payloadA);
        chain.add((byte) 2, payloadB);
    });

    WalReplayResult result = wal.replay((lsn0, op, bytes) -> {
        restore(lsn0, op, bytes);
        return true;                                    // false = 中止回放
    });

    wal.markCheckpoint(result.lastLsn());               // 业务持久化完成后推进
    wal.purgeCheckpointed(1);                            // 清理旧分片
}
```

| 能力 | 说明 |
| --- | --- |
| `append(byte op, byte[] payload)` | 追加，返回 LSN |
| `appendChain(WalChainHandler)` | 链式事务，回调内 `chain.add(op, payload)` |
| `replay(handler)` | 从 checkpoint 之后回放，成功后自动推进 checkpoint |
| `replay(long fromLsn, handler)` / `replay(long, long, handler)` | 指定范围回放 |
| `loadCheckpoint` / `markCheckpoint` / `resetCheckpoint` / `forceCheckpoint` | checkpoint 管理 |
| `findByLsn` / `listSegments` / `currentSegment` | 定位与分片信息 |
| `purgeCheckpointed(keep)` | 删除已 checkpoint 的旧分片 |
| 实现 | `SimpleWalLog`（单文件）、`SegmentWalLog`（分片+索引）、`CHRONICLE`/`KAFKA`（由外部 starter 提供） |

存储侧另有 `datasource.wal.WalStoreSystem`（`wal-kv` / `wal-ts` / `wal-vec` / `wal-filesearch`），把 WAL 与分片 B+Tree 索引组合成 KV/时序/向量/文件检索存储。

### 6.5 目录监听（`lang.directory`）

```java
import com.chua.common.support.lang.directory.*;

DirectoryWatcher watcher = new DirectoryWatcher("./watch")
        .addListener(new SimplePolledListener() {
            @Override
            public void onCreate(WatcherEvent event, EventObserver observer) {
                System.out.println("新增: " + observer.getFullPath());
            }

            @Override
            public void onModify(WatcherEvent event, EventObserver observer) {
                System.out.println("修改: " + observer.getFullPath());
            }

            @Override
            public void onDelete(WatcherEvent event, EventObserver observer) {
                System.out.println("删除: " + observer.getFullPath());
            }
        });

watcher.start();   // 后台线程消费 WatchService
// ...
watcher.stop();
```

`PolledListener` 的 5 个回调全部是 `default`：`onCreate` / `onModify` / `onDelete` / `onOverflow` / `onError`，按需覆写。`DiffPolledDirectory` 与 `PolledDirectory`（SPI `filesystem`）提供「快照 + 差分」的轮询式实现；`EventObserver` 携带路径、文件名、时间戳。

---

## 7. 网络

### 7.1 HTTP 客户端（`network.client`）

同步返回 `ClientResponse`，异步返回 **Reactor `Mono`**（不是 `CompletableFuture`）。

**两级契约**：`network.client.Client` 是与 `network.server.Server` 成对的顶层生命周期；在此之上有两个并列的二级接口，按需实现，`Client` 本身保持最小。

| 二级接口 | 面向 | 能力 |
| --- | --- | --- |
| `ConfigPoolClient<T extends Client>` | 建连有成本、需复用连接（FTP / SSH / SFTP / SMB / DB 代理） | `pool(Number)`、`borrow()`/`release()`、`guard()`、`borrowHealthy()` |
| `AsyncClient<T>` | 需要流式与事件驱动 | `connectAsync()`/`disconnectAsync()` 返回 `Mono`；`onStart`/`onStarted`/`onClose`/`onClosed` 四段生命周期 + `onEvent` 业务数据帧；`events()` 暴露成 `Flux<T>` |

**异步与事件**（`AsyncClient`）：四段生命周期区分「发起」与「已完成」——`connect() → onStart → onStarted`、`disconnect() → onClose → onClosed`。建连/关闭都可能耗时（握手、排空），只给一个回调会在握手未完成时就被当成已连接。`onEvent` 承载业务数据帧，与 `events()` 的 `Flux` 同源同序。

```java
import com.chua.common.support.network.client.AsyncClient;

try (AsyncClient<byte[]> client = MyAsyncClient.create(setting)) {
    client.onStart(() -> log.info("建连中"))
          .onStarted(() -> log.info("已连接"))
          .onEvent(frame -> handle(frame))
          .onClose(() -> log.info("关闭中"))
          .onClosed(() -> log.info("已关闭"));

    client.connectAsync().block(Duration.ofSeconds(5));

    // 帧也能当流用
    client.events().filter(f -> f.length > 0).subscribe(this::write);
}
```

既有的 `SyncFlowListener` 可直接挂上（`AsyncClient.listener(syncListener)`），sync 客户端也能 `asAsync()` 取异步视图，不必重写回调。

**池化**（`ConfigPoolClient`）示例：

```java
import com.chua.common.support.network.client.ConfigPoolClient;

// 三种模式（与 pool/PooledObjectClient 的数量语义一致）
//   null / <=1  单例：所有借出返回同一实例（默认）
//   >1          池化：GenericObjectPool，上限即大小
//   0           关闭池化：每次 borrow() 都新建
try (ConfigPoolClient<MyConn> pooled = MyPooledClient.pooled(8)) {
    // 推荐：守卫自动归还，异常也归还
    try (ConfigPoolClient.Guard<MyConn> guard = pooled.guard()) {
        guard.get().execute("...");
    }

    // 或手动借还
    MyConn conn = pooled.borrow();
    try {
        conn.execute("...");
    } finally {
        pooled.release(conn);
    }

    // 借到失效连接时自动剔除并重借一次
    MyConn healthy = pooled.borrowHealthy();
    pooled.release(healthy);
}
```

子类两种写法：**包装器形态** `AbstractConfigPoolClient(Supplier<T>)`（推荐，自身不是 `T`）；**自身即实例形态** `AbstractConfigPoolClient(Object selfMarker)`（单例返回 `this`，要求池化会抛 `IllegalArgumentException`——一个对象不能既当池又当池内实例）。`close()` 幂等，会先关池（池内实例的 `Client.close()` 被调用）再执行一次 `doClose()`。验收见 `ConfigPoolClientTest` 9/9（含 8 线程 × 50 轮并发无泄漏、峰值不超上限）。

```java
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.network.client.ClientResponse;

ClientResponse resp = HttpClientFactory.of("https://api.example.com/users")
        .header("Authorization", "Bearer token")
        .query("page", "1")
        .readTimeout(10_000)
        .get();

if (resp.isSuccess()) {
    System.out.println(resp.getBodyString());
    String trace = resp.getHeader("X-Trace-Id");
}
```

```java
// POST JSON
HttpClientFactory.of("https://api.example.com/users")
        .json()
        .body("{\"name\":\"张三\"}")
        .post();

// 表单 / 文件上传
HttpClientFactory.of("https://api.example.com/upload")
        .formData("file", bytes, "image/png", "photo.png")
        .formData("desc", "hello")
        .post();

// 鉴权
HttpClientFactory.of(url).auth(token).get();          // Bearer
HttpClientFactory.of(url).authBasic("admin", "123").get();

// 异步（Mono）
HttpClientFactory.of(url)
        .getAsync()
        .map(ClientResponse::getBodyString)
        .subscribe(System.out::println);

// 回调
HttpClientFactory.of(url).getAsync(r -> System.out.println(r.getBodyString()));

// cURL 互转
ClientResponse r = HttpClientFactory.curl("curl -X POST https://x -d 'a=1'");
String curl = HttpClientFactory.of(url).header("A", "b").toCurl();
```

#### 底层执行器 SPI：实现可以换

HTTP 客户端是**两层**结构，日常用的 `HttpClient` 不绑定具体库：

```
HttpClient（统一接口，返回 ClientResponse / Mono）
   └── DefaultHttpClient（拦截器链 + 委托）
         └── HttpClientExecutor（SPI：okhttp / httpclient5 / httpclient / jdk）
```

| SPI 名称 | 实现 | 提供模块 | 说明 |
| --- | --- | --- | --- |
| `okhttp` | `com.chua.okhttp.support.executor.OkHttpExecutor` | `utils-support-okhttp-starter` | 需 okhttp3 依赖 |
| `httpclient5` | `HttpClient5Executor` | `utils-support-httpclient-starter` | Apache HttpClient5 |
| `httpclient` | 预留名称（HttpClient4） | 无内置实现 | 未注册时被跳过 |
| `jdk` | `JdkHttpClientExecutor` | 本模块内置 | 无外部依赖，始终可用；异步走 `sendAsync()` |

选择规则：

1. `HttpClientFactory.getClient()` 按 **okhttp → httpclient5 → httpclient → jdk** 顺序找第一个 `isAvailable() == true` 的执行器；
2. 全部不可用（例如没引入 okhttp/httpclient5）时回退 JDK；
3. 想强制指定，用 `getClient("okhttp")`；指定名称不可用时同样回退 JDK，不会抛错。

```java
import com.chua.common.support.network.client.HttpClient;
import com.chua.common.support.network.client.HttpClientFactory;
import com.chua.common.support.network.http.HttpMethod;

HttpClient okhttp = HttpClientFactory.getClient("okhttp");       // 强制 OkHttp
HttpClient hc5    = HttpClientFactory.getClient("httpclient5");  // 强制 HttpClient5
HttpClient jdk    = HttpClientFactory.getClient("jdk");          // 强制 JDK
HttpClient fresh  = HttpClientFactory.newClient();               // 不缓存的新实例
HttpClient global = HttpClientFactory.getClient();               // 全局单例（自动选）

// 强制实现 + 链式请求（HttpClientFactory.of(...) 用的是全局单例）
ClientResponse resp = okhttp.request("https://api.example.com/users", HttpMethod.GET)
        .header("Authorization", "Bearer token")
        .query("page", "1")
        .execute();
```

自定义执行器（例如接入 Netty 或公司内部 HTTP 栈）：

```java
@Spi("my-http")
public class MyExecutor implements HttpClientExecutor {
    @Override public String getName() { return "my-http"; }
    @Override public boolean isAvailable() { return true; }
    @Override public int getOrder() { return 50; }   // 越小越优先
    @Override public ClientResponse execute(ClientRequest request) throws Exception {
        // 发请求并转换成 ClientResponse
    }
}
```

```text
src/main/resources/META-INF/extensions/com.chua.common.support.network.client.spi.HttpClientExecutor
my-http=com.example.MyExecutor
```

注册后即可 `HttpClientFactory.getClient("my-http")`；`DefaultHttpClient` 会自动套上应用层/网络层拦截器链。

其它能力：`connectTimeout` / `readTimeout` / `keepAliveTimeout`、`proxy(host, port)`、`ipPool(pool)`（出口 IP 轮换，见 7.1.1）、`interceptor(...)`、`onRedirect(...)`、`path(...)`、`params(Map)`、`method(HttpMethod)`、`CollapseHttpClient`（请求合并）、`TtlResponseCache`（TTL 缓存）、`HttpApiFactory`（接口式声明）。

#### 失败自动重试

请求级 `retry(n)`，或全局 `ClientSetting.setMaxRetries(n)`（请求级优先；默认 0 = 不重试）：

```java
ClientResponse resp = HttpClientFactory.of("https://api.example.com/users")
        .retry(3)                 // 最多重试 3 次（共 4 次尝试）
        .get();
```

重试语义（`HttpRetrySupport`）：

- 只重试**幂等方法**：`GET` / `HEAD` / `OPTIONS` / `PUT` / `DELETE`；`POST` / `PATCH` 从不重试；
- 可重试条件：连接失败（IO 异常），或状态码 `408` / `425` / `429` / `5xx`；
- 退避：指数退避，200ms 起步、上限 2s，叠加随机抖动；响应带 `Retry-After` 头时优先采用（上限 5s）；
- 重试发生在拦截器链最内层，拦截器与回调不会随重试重复执行；
- 异步 `getAsync()` 等同样支持重试（在调度线程上串行重试）。

#### 出口 IP 轮换（`network.ip.pool`）

`IpPool` 管理一批出口 IP（代理地址），按策略借出/归还，来源二选一：SPI 聚合全部 `IpCollector` 实现，或手工注入条目清单。采集器 SPI 契约在 `network.ip.pool.IpCollector`（默认 `none` = 空采集器，真实采集器如代理服务商 API / 静态名单 / 隧道服务由各 starter 用独立 SPI 名注册，不得抢占默认名）：

```text
src/main/resources/META-INF/extensions/com.chua.common.support.network.ip.pool.IpCollector
proxy-api=com.example.ProxyApiIpCollector
```

```java
import com.chua.common.support.network.ip.pool.IpPool;
import com.chua.common.support.network.ip.pool.IpEntry;

// SPI 聚合：自动装载全部 IpCollector 实现
try (IpPool pool = IpPool.create()) {
    IpEntry ip = pool.borrow();          // ROUND_ROBIN 轮转；池空返回 null，不得伪造
    if (ip == null) {
        throw new IllegalStateException("无可用出口 IP");
    }
    try {
        // ip.proxyString() = http://host:port 或 socks5://host:port
    } finally {
        pool.release(ip, true);          // 失败传 false，累计达阈值（默认 3 次）剔除
    }
}
```

HTTP 客户端挂载轮换（未显式 `proxy(...)` 时每个请求借出一个出口 IP；显式代理优先；socks5 条目在 HTTP 客户端侧跳过借用；池空不阻断请求）：

```java
ClientResponse resp = HttpClientFactory.of("https://api.example.com")
        .ipPool(IpPool.create())
        .get();
```

`ChatClientSetting#ipPool` 同口径：OpenAI 系客户端（`openai` / `openai-response`）每次调用从池借出出口 IP 作为代理，优先于静态 `proxy`，池空回落静态代理、再回落直连；socks5 条目在 JDK HttpClient 侧按 SOCKS 代理生效。

### 7.2 服务端（`network.server`）

`Server` 是协议无关接口（`start/stop/isRunning/getPort/getServerUrl`），实现按 SPI 名称装配：

| 类别 | SPI 名称 | 实现 |
| --- | --- | --- |
| HTTP | `jdk` / `jdk-http`、`nio` / `nio-http`、`aio` / `aio-http` / `iocp` | `JdkHttpServer`、`NioHttpServer`、`AioHttpServer` |
| TCP | `jdk-tcp` / `tcp`、`aio-tcp` / `tcp-aio` | `JdkTcpServer`、`AioTcpServer` |
| UDP | `jdk-udp` | `JdkUdpServer` |
| Telnet | `jdk-telnet` | `JdkTelnetServer` |
| WebSocket | `jdk-websocket` | `JdkWebSocketServer` |
| FTP | `ftp` / `ftps` | `FtpServer` / `FtpsServer` |
| SIP | `sip` | `SipServer` |
| 协议嗅探 | `sniff-tcp` | `ProtocolSniffingTcpServer` |
| 代理 | `http-proxy`、`jdk-http-proxy`、`socks5-proxy`、`tcp-proxy`、`aio-http-proxy`、`aio-tcp-proxy` | 对应 `*ProxyServer`；`jdk-http-proxy` 为纯字节透传变体（`JdkHttpProxyServer`） |

```java
import com.chua.common.support.network.server.Server;
import com.chua.common.support.network.server.ServerBuilder;
import com.chua.common.support.network.http.HttpMethod;

Server server = ServerBuilder.create()
        .type("jdk")                 // jdk / nio / aio
        .host("0.0.0.0")
        .port(8080)
        .mapping("/hello", HttpMethod.GET, (req, resp) -> resp.setResult("Hello"))
        .mapping("/api/users", HttpMethod.POST, userHandler)
        .build();

server.start();
System.out.println(server.getServerUrl());   // http://localhost:8080/
server.isRunning();
server.stop();

// 或：Server server = Server.builder().port(8080).build();
```

- `ServerSetting`：线程数、`maxConnections`、`backlog`、`tcpNoDelay`、空闲超时、缓冲区、CORS、安全响应头（`securityHeaders`，默认关闭）、SSL、Reactor 模式等。
- 网络 I/O 选择：`ioMode`（`auto` / `epoll` / `io_uring`）、`ioStrict`（显式模式不可用或没有可用后端时启动失败；也可用 `-Dplugin.network.io.strict=true` 全局开启）。解析结果写入只读 `effectiveIoBackend` 并打印 `[io] ...` 日志；JDK 系传输层由 JVM 固定，该配置不会切换其实现，主要用于原生实现选择与诊断。
- 零拷贝请求体：`ServerRequest#getBodyView()` 返回只读 `ByteBuffer` 视图；默认实现返回 `null`（调用方必须回退 `getBody()`）。视图只在本次请求处理期间有效，Keep-Alive 复用连接后会被覆盖；跨线程或长期持有必须复制。
- 零拷贝响应：`ServerResponse#end(ByteBuffer)` 默认复制视图后走 `end(byte[])`；支持零拷贝的传输实现（如 NIO 合并写路径）可覆写以避免物化 `byte[]`。视图内容在响应写出前不得修改。
- 传输加密：`ServerSetting.encrypt` / `encryptType` / `encryptKey`，基于 `StreamCodec` SPI，未知类型启动即失败；`JdkTcpServer`、`AioTcpServer`、`VertxTcpServer` 已支持，`SipServer` 经 `SipConfig.encrypt` 走同一套线格式。

  `StreamCodec` 注册名：

  | 名称 | 实现 | 说明 |
  | --- | --- | --- |
  | `aes-gcm` / `aes` | `AesGcmStreamCodec` | AES-GCM 认证加密；`aes` 与 `AesCbcCodec` 的同名别名冲突，建议显式写 `aes-gcm` |
  | `aes-cbc` | `AesCbcCodec` | AES-CBC；使用前确认填充与 IV 约定与对端一致 |
  | `sm4` / `sm4-ecb` | `Sm4Codec` | 国密 SM4 |
  | `des` | `DesCodec` | DES（兼容旧链路，不建议新系统使用） |
  | `hex` | `HexCodec` | 十六进制透传/可读编码，不是加密 |
  | `keylog` / `hpke` | `KeyLogStreamCodec` | keylog 线格式；具体密钥材料由调用方提供 |

  同一 `aes` 别名被两个实现声明，选择时不要依赖简称；优先 `aes-gcm` / `aes-cbc`。
- 共享容器：`ServerBuilder.objectContext(ctx)`，多个 Server 复用同一套 Bean。
- 过滤器 SPI：`ServerFilter`（`ip`、`firewall`、`rate-limit`、`routing`、`request-id`、`request-timeout`、`ipc`、`response-rewrite`、`gzip`、`cors`、`ws-proxy`、`url-mapping`、`invoker_inject`、`ai_token`）。
- WebSocket 升级接管（当前仅 `NioHttpServer`）：过滤器同时实现 `WebSocketUpgradeHandler` 后，传输层在 101 握手完成后按过滤器顺序选第一个 `isEnabled()` 且 `supportsWebSocket(request)` 的处理器，命中即把整条连接交给 `handleWebSocket(request, session)`，不再进入主题分发；未命中保持原 WebSocket 主题分发。传输层只按协议路径与启用状态选择，不参与业务鉴权。
- 注解驱动：`ServerHandlerAnnotationParser`（`request-method`、`ipc-method`）、`HandlerMethodArgumentResolver`、`ListenerParser`（`javax` / `custom` / `objectcontext`）。

#### 健康探针与指标端点（默认关闭）

内建两个管理端点过滤器，由 `ServerSetting.ManagementConfig` 统一开关，**默认全部关闭**
（端点会暴露 QPS、延迟分布、连接数等运行时信息，建议接入网关鉴权后再开启）：

```java
ServerSetting setting = ServerSetting.defaults();
setting.getManagement().setMetricsEnabled(true);    // GET /metrics
setting.getManagement().setHealthEnabled(true);     // /healthz /ping /readyz

AbstractServer server = new NioHttpServer(setting); // 各 Server 实现均支持
server.registerMapping("/hello", HttpMethod.GET, (req, resp) -> resp.setResult("ok"));
server.start();
```

| 端点 | 开关 | 默认路径 | 行为 |
| --- | --- | --- | --- |
| 健康探针 | `management.healthEnabled` | `/healthz`、`/ping`、`/readyz` | GET 命中即短路返回 200，不进入路由与业务处理 |
| 指标端点 | `management.metricsEnabled` | `/metrics` | GET 返回 Prometheus 文本格式指标，可被 Pull 型采集器直接抓取 |

- 路径可改：`setMetricsPath(...)`、`setHealthPaths(Set.of(...))`；
- 过滤器在服务构造期挂载，开关**每请求实时读取**——服务构造完成后再回填配置同样生效；
- `/metrics` 数据与 `ServerMetrics` 同源：请求总数、活跃/峰值请求数、错误数、连接数（当前/峰值/累计/拒绝）、延迟直方图（`le_1ms`…`le_5000ms`、`gt_5000ms`、`le_inf`）、平均/最大延迟、运行时长。

### 7.3 同步（`network.sync`）

`SyncServer` / `SyncClient` 四套传输：`http`、`websocket`、`tcp`、`udp`。`websocket` 支持 `ws` 与 `wss`（`wss` 自动建立 TLS 连接并完成握手）。旧版 `com.chua.common.support.sync`（Input/Output/Sink）仍保留，但新项目请用 `utils-support-datasync-starter`。

### 7.4 发现与对等网格（`network.discovery`、`scatter`）

- `ServiceDiscovery` SPI 有三个实现，按名称取用（查找大小写不敏感，声明名以源码为准）：

  | SPI 名 | 实现 | 定位 |
  | --- | --- | --- |
  | `peerMesh` | `PeerMeshDiscovery` | 无中心 P2P：TCP 节点表、心跳与故障剔除，支持 C / SEED / C-SEED 三种启动发现模式 |
  | `registry-hub` | `RegistryHubServiceDiscovery` | 内嵌/独立注册中心：独立进程时只维护服务表；与应用同进程时直接以本实例注册/查询。变更广播给在线客户端，客户端掉线时回收其注册 |
  | `registry-client` | `RegistryClientServiceDiscovery` | 注册中心客户端：本地注册即时生效并同步 hub；启动拉全量快照，之后靠 hub 增量事件保持一致 |

  `registry-hub` / `registry-client` 基于 `SyncServer` / `SyncClient` 传输（协议消息 `RegistrySyncMessage`）：上行与快照请求走共享主题，下行快照/事件走客户端专属主题，避免 HTTP 传输下事件串流。
- `scatter`：无中心化集群，帧协议最小化，TCP/UDP 传输。**四条 SPI 边界**：发现方式 `ScatterDiscoveryProvider`（内置 `seed` / `udp` / `route`；DNS 等扩展按 SPI 名引入）、节点服务端 `ScatterNodeServerProvider`（内置 `tcp` / `udp`，KCP 在 `utils-support-kcp-starter`）、帧传输 `ScatterFrameTransport`（内置 `tcp` / `udp`，按发现到的节点协议选择；KCP 同上）、远程客户端 `ScatterRemoteClient`；核心零协议实现依赖。**类型化构建器（配置入口统一在 common 的 `com.chua.common.support.scatter.builder`，SPI 实现在各模块）**：`ScatterBuilder.tcp()/udp()`、`DnsScatterBuilder.dnsTcp()/dnsUdp()`、`KcpScatterBuilder.kcp()` 各自只接受本家参数前缀。**TCP/UDP 能力面分离**：`TcpScatterBuilder` 负责 seed 引导与同端口网段 gossip（`seeds`/`subnet`），`UdpScatterBuilder` 只做广播/多播（`multicastGroup`），互相传对方的参数会直接抛 `UnsupportedOperationException`。
- 负载均衡：`getService(path, balance, protocol)` 内置 `weight`（默认）/ `random` / `round` 策略，seed 引导节点不参与业务选取；成员自动注册、变更可订阅（详见下文）。

#### 发现方式三选一（`ScatterSetting`）

| 发现方式 | 触发条件 | 行为 |
|---|---|---|
| **自动发现**（默认） | 未配置 `seeds` 且 `autoDiscovery=true` | `tcp`（默认协议）：按网段 gossip 扫描，`subnet` 为空时**默认本机同网段**（自动推断本机非回环 IPv4 所在网段）；`udp`：**多播 + 广播**宣告（`multicastGroup`，默认 `239.255.0.1`） |
| **seed 引导** | `seeds` 非空（优先于自动发现） | 仅与 seed 同步 hash、seed 扩散、最小 `nodeId` 选举；seed 全失联时自动降级 gossip + 选举 |
| **DNS 服务发现** | `discovery("dns")` 或 `options["dns.zone"]` 非空（低于 seed，高于 udp/tcp） | 节点表承载在 DNS SRV/TXT/A 记录：`DnsScatterDiscovery` 由 `utils-support-dns-starter` 作为 `ScatterDiscoveryProvider` SPI 实现提供；发布走内嵌 `DnsServerProvider`（每轮刷新）或云 `DnsProvider`（启动登记一次），解析走 `DnsResolverProvider`；适合跨网段/跨机房、多播与网段扫描不可达的场景 |
| **扩展发现** | 显式 `discovery("<SPI 名>")` | scatter 核心只按 `ScatterDiscoveryProvider` 名字/支持度选择，不依赖具体协议类型；新增发现方式 = 引入一个注册了该 SPI 的 starter，核心零改动 |

```java
import com.chua.common.support.network.dns.DnsConfig;
import com.chua.common.support.network.dns.DnsServerProvider;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;

// ① 自动发现（默认）：tcp，本机同网段 gossip 扫描，零配置
try (Scatter scatter = ScatterBuilder.tcp()
        .nodeId("node-1")
        .groupId("order")
        .port(19001)                     // 自动发现要求固定端口
        .build()) {
    scatter.start();
}

// ② 自动发现：udp，多播 + 广播宣告
try (Scatter scatter = ScatterBuilder.udp()
        .nodeId("node-2")
        .groupId("order")
        .port(19001)
        .multicastGroup("239.255.0.1")   // 缺省即此值
        .build()) {
    scatter.start();
}

// ③ seed 引导模式
try (Scatter scatter = ScatterBuilder.tcp()
        .nodeId("node-3")
        .groupId("order")
        .port(19001)
        .seeds("192.168.1.10:19001")
        .build()) {
    scatter.start();
}

// ④ DNS 服务发现：DNS 实现来自 utils-support-dns-starter（SPI：ScatterDiscoveryProvider=dns）
// 本模块只认 SPI 名与 options，不 import 任何 network.dns 类型。
try (Scatter scatter = ScatterBuilder.tcp()
        .nodeId("node-4")
        .groupId("order")
        .port(19001)
        .discovery("dns")                    // 未显式指定时也可由 options["dns.zone"] 自动选中
        .option("dns.zone", "scatter.local")  // SRV 名 _scatter-order._tcp.scatter.local
        .option("dns.resolver", "dnsjava")    // 或 jndi
        .option("dns.server", "dnsjava")      // 内嵌服务端按名创建并启动（0.19+ 内置 simple 亦可）
        .option("dns.server-port", 5353)      // 53 需管理员权限
        .build()) {
    scatter.start();
}

// 也可注入现成实例（不再按名创建）：.option("dns.server-instance", provider)
// 或云 DNS：.option("dns.publisher", "cloudflare") / .option("dns.publisher-instance", dnsProvider)
```

> 注意：自动发现要求各节点使用**固定且一致**的 `port`（`port=0` 系统分配时无法定位对端，会告警并跳过发现）；自动发现/seed 均可显式传 `subnet("192.168.1.0/24")` 覆盖默认网段。

#### 服务注册与负载均衡（默认 `weight`）

**相同服务自动注册**：节点 `start()` 后，每轮发现都会把自身写入 `servicePath` 成员表（默认 `/scatter`，可用 `.servicePath(...)` 修改），权重为按 CPU/内存负载计算的动态值（0.1~1.0，每轮刷新）；同 `groupId` 的节点经发现协议自动互见，**无需手工注册**即组成同一服务列表。`registerService` / `updateService` / `unregisterService` 用于登记**额外端点**（如本进程内其它服务端口）。

> `nodeId` 即成员表中的实例标识（`serverId`），**全网必须唯一**。零配置（不设 `nodeId`）时框架会在启动时按「宣告地址:组网端口-uuid」生成一个，避免 null 互覆盖，但该值不稳定（重启即变）；Spring 侧建议默认取 `spring.application.name + "@" + ip + ":" + port`：单实例部署可直接用应用名；**多实例必须带实例后缀**，否则同应用多副本按 `serverId` 去重后成员表只剩一个，负载均衡也只剩一个。

```java
import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;
import com.chua.common.support.scatter.ScatterServiceDiscovery;
import com.chua.common.support.scatter.ScatterStats;

// 节点 A（seed，192.168.1.10）
Scatter a = ScatterBuilder.tcp()
        .nodeId("order-1").groupId("order")
        .host("192.168.1.10").port(19001)
        .autoDiscoveryInterval(1000).heartbeatInterval(2000)
        .persistenceEnabled(false)
        .build();
a.start();

// 节点 B：seeds 指向 A，加入同一分组
Scatter b = ScatterBuilder.tcp()
        .nodeId("order-2").groupId("order")
        .port(19002)
        .seeds("192.168.1.10:19001")
        .autoDiscoveryInterval(1000).heartbeatInterval(2000)
        .persistenceEnabled(false)
        .build();
b.start();

ScatterServiceDiscovery d = b.discovery();
// 成员表：A、B 已自动注册，直接可查
java.util.Set<Discovery> all = d.getServiceAll("/scatter");
// 负载均衡取一个实例：默认 weight（动态权重），可选 "random"、"round"（别名 "polling"）
Discovery one = d.getService("/scatter");
Discovery rnd = d.getService("/scatter", "random");
// 成员变更订阅（ADD/UPDATE/REMOVE，仅回调订阅之后的变更；全量请先 getServiceAll）
d.subscribe((serverName, discovery, event) ->
        System.out.println(event + " " + discovery.getServerId()));
// 观测快照：成员表 + 发现/同步/心跳/帧计数（含鉴权失败 authFail、被拒成员 rejected）
ScatterStats stats = d.stats();
// 优雅离网：广播 LEAVE，对端立即剔除本节点（不等心跳超限）；随后 close() 释放端口
a.discovery().leave();
a.close();
b.close();
```

负载均衡行为（`AbstractServiceDiscovery#getService`）：

| 事项 | 说明 |
|---|---|
| 默认策略 | `weight`（`balance` 参数为空时）；策略为 `LoadBalance` SPI（`lang.balance`），可自行扩展注册 |
| 内置策略 | `weight`（按动态权重）、`random`、`round`（别名 `polling`） |
| weight 衰减与复位 | 命中节点权重减半；总权重低于初始总量的 **1/1024** 时，按各节点初始权重归一化复位（保持相对比例），避免长期运行退化为总选首节点 |
| 未知策略 | 回落返回列表第一个实例 |
| 路径未命中 | `getService` 在精确路径无实例时回退 `getPath` 的向上回溯（父级 / 根路径），仅在未命中时付该成本 |
| seed/网关节点 | 成员 metadata `seed=true` 的节点只做发现引导，**不参与业务负载均衡** |
| 分组隔离 | `getService(path, scatterId, balance, protocol)` 仅在相同 `scatterId`（即 `groupId`）内选取；`protocol` 非空时按协议过滤 |
| 实例缓存 | 服务表未变化时复用同一 `LoadBalance` 实例（保持 weight 衰减等状态），表变化时自动重建 |

> 鉴权：组网可用共享 token，通过 `ScatterSetting#setAuthToken(...)` 设置（builder 暂未提供对应链式方法）；token 不匹配的帧会被拒绝并计入 `stats().getAuthFailFrames()`。

#### 与 Spring 集成

utils 层只提供 SPI 契约与纯 Java 实现；Spring Boot 侧做成**独立 starter**（谁用谁依赖，不并入 `spring-support-common-starter` 默认依赖，避免给所有宿主引入节点服务端线程与定时发现开销），并按「依赖即用」做条件装配：未配置 scatter 时零副作用。**宿主接入口径**：由应用型宿主的**根 pom** 统一引入——如 api 侧在 `spring-support-api-parent` 的 `<dependencies>` 声明一次、全部子模块继承；scatter 节点只在真正启动的 Spring Boot 应用进程里装配，引在无人启动的 library starter 上没有意义。启用后以下均为 starter 的**一等配置项**（缺省自动回落，均可显式覆盖）：

| starter 配置项 | 缺省回落 | 说明 |
|---|---|---|
| `scatter.node-id` | `{spring.application.name}@{ip}:{port}` | 实例标识，全网唯一（多实例防 `serverId` 撞车去重） |
| `scatter.service-path` | `/{spring.application.name}` | **服务分组**：同类服务聚在同一成员表，`getService("/order")` 即 order 全部实例 |
| `scatter.group` | `default` | **组网范围**（哪些节点互相同步成员表）；跨服务调用靠查不同 `service-path`，勿当服务分组用 |
| `scatter.context-path` | `${server.servlet.context-path}`（WebFlux `${spring.webflux.base-path}`） | **业务地址前缀**：进注册条目 metadata，拼 URL 时自动前置 |
| `scatter.self-balance` | `true` | **自我负载均衡**：注入 Filter 拦截本服务请求，按 `service-path` 从 scatter 池选实例转发；本节点在池内，天然兜底 |
| `scatter.protocol` / `port` / `seeds` / `subnet` | `tcp` / 默认端口 / 空 / 本机网段 | 组网传输与发现拓扑；同机撞节点端口、跨网段时才需显式配置 |

> **服务分组与组网范围是两个维度**：`service-path` 决定「同类服务落在哪张成员表」（多应用同属一个逻辑服务组时，显式配成同一路径）；`group` 决定「哪些节点互见」。不要拿 `group` 当服务分组用。

**自我负载均衡（`self-balance`，默认 `true`）**：开启后 starter 向 Servlet 链注入一个 Filter，拦截进入本服务的请求，按 `service-path` 从 scatter 池 `getService(servicePath, balance)` 选取实例：选中**其它**实例则转发过去（转发请求带标记头，Filter 对带标记的请求直接放行，防死循环）；选中自己、池内仅本节点或转发异常时**兜底本地处理**——本节点本身就在 scatter 池里，天然有兜底。WebSocket 升级、文件流等不宜转发的请求直接放行本地。

**转发实现是进程内反向代理，不是 Servlet forward**：`RequestDispatcher#forward` 只能转发到**同一容器内**的资源，跨实例转发必须走 HTTP 反向代理。Filter **选实例**用 scatter 自身方法（`getService(servicePath, balance)`），**送请求**用本层 `HttpClient`（`com.chua.common.support.network.client.HttpClient`，经 `HttpClientFactory.of(url)` 构建；执行器走 SPI：okhttp > httpclient5 > httpclient4 > jdk 兜底）向 `http://{host}:{业务端口}{context-path}{uri}` 发起同方法请求：请求头透传（剥离 `Host`、`Connection`、`Content-Length`、`Transfer-Encoding` 等逐跳头，附加 `X-Forwarded-For` / `X-Forwarded-Proto` 与防循环标记头），请求体按字节透传；响应码、响应头（同样剥逐跳头）与响应体回写客户端。大文件上传、SSE、WebSocket 升级与异步 Servlet 请求（`request.isAsyncStarted()`）不做代理，直接放行本地。

> **为什么转发腿是 HTTP，而不复用 scatter 的 TCP 通道**：scatter 节点间「监听 + 互访」全部走本层 `Server` 体系——服务端 `ScatterTcpNodeServer extends AbstractProxyServer`（TCP 短连接帧服务；UDP 宣告走 `UdpScatterNodeServer`），客户端走 `JdkTcpClient`，帧协议为自定义二进制 `ScatterFrame`（REQ/PUSH/RESP/ACK/ELEC/DISC/LEAVE，单帧 16MB 上限、一请求一响应一断）。这是**控制面**：只承载成员表同步、心跳、选举与离网通知，没有业务请求通道。而 self-balance 转发的是**业务 HTTP 请求**，目标是对方实例的 Servlet 端点：若塞进 scatter 帧，需要新造帧类型并序列化 method/headers/body，受 16MB 单帧与无流式语义限制，且对端 scatter 服务端拿到帧后仍要回环调用自己的业务端口（本质还是 HTTP），或另造一套路由/参数绑定——多一跳、多一套协议，无收益。utils 自带的 `HttpReverseProxyServerFilter` 即同一组合：`ServerFilter` 在入口接请求，底层用 HTTP 客户端向下游转发。

**contextPath 与双端口口径**：注册条目必须携带业务前缀，否则消费方拼出的地址调不通。承载点用 `Discovery` 的 `metadata`（`ScatterSetting#setMetadata(...)` 会自动叠加进注册条目）；URL 拼接由 starter 侧封装在 `Discovery#createUrl` 结果上自动前置 contextPath，调用方无感——不要把 Spring 概念下沉进 utils。另注意 scatter 节点端口（组网/gossip）与业务 HTTP 端口（`server.port`）是两个端口：业务服务发现注册/查询业务端点（`server.port` + context-path），不要拿组网地址当业务调用地址。

**接入示例**：

utils 侧（纯 Java：控制面 = 本层 `Server` 体系，TCP/UDP + `ScatterFrame`；`AbstractProxyServer` 骨架 + `JdkTcpClient`）：

```java
import com.chua.common.support.network.discovery.Discovery;
import com.chua.common.support.scatter.Scatter;
import com.chua.common.support.scatter.ScatterBuilder;

Scatter scatter = ScatterBuilder.tcp()
        .nodeId("order@192.168.1.10:29810")   // 缺省自动回落 {name}@{ip}:{port}
        .servicePath("/order")                 // 服务分组（同类服务同一路径）
        .groupId("default")                    // 组网范围（哪些节点互见）
        .port(29810)                           // 组网端口（≠业务端口 server.port）
        .seeds("192.168.1.1:29810", "192.168.1.2:29810")
        .build();
scatter.start();

// 查询某服务分组的全部实例（self-balance 的「选实例」就是这一步）
List<Discovery> members = scatter.discovery().getServiceAll("/order");
```

Spring Boot 侧（`spring-support-scatter-starter`，以下均为一等配置项、可缺省回落）：

```yaml
spring:
  application:
    name: order-service

scatter:
  self-balance: true       # 默认 true：Filter 拦截本服务请求，按 service-path 转发
  # 以下均可缺省，显式覆盖示例：
  # service-path: /order      # 服务分组（缺省 /{spring.application.name}）
  # group: default            # 组网范围
  # context-path: /api        # 业务地址前缀（缺省取 server.servlet.context-path）
  # protocol: tcp             # tcp / udp
  # port: 29810               # 组网端口
  # seeds: 192.168.1.1:29810,192.168.1.2:29810
```

#### 大规模部署：请配置多个 seed 节点

`scatter` 的 seed 不只是启动引导点，更是**常态同步中枢**。`SeedModeDiscovery` 有两种工作模式：

| 模式 | 同步路径 | 收敛速度 |
|---|---|---|
| seed 可用（常态） | 每轮发现向 seed 拉取全量视图，并向 seed PUSH 自身；新信息最多两跳（节点→seed→全体）传遍全网 | 与规模基本无关（~O(1) 轮） |
| seed 全部失联（降级） | `degradeSync`：已发现节点之间互相 gossip（每轮 `gossipTargetCount` 个目标），同时按最小 `nodeId` 选举新 seed（ELEC 广播，当选地址自动补进各节点 `seeds`） | ~O(log N) 轮 × 心跳周期，大规模下明显变慢 |

因此**小规模（几个节点）可以不配 seed**，降级 gossip 就够用；**大规模必须配 seed**，否则同步收敛会随节点数变慢。规模建议：

- **至少配 3~5 个 seed**，写进**所有节点**的 `seeds(...)` 列表：既分摊同步/注册流量（避免单 seed 热点），又保证单台 seed 宕机不触发降级。
- seed 尽量跨机房/跨分片分布；多 JVM 分片部署时，每个分片选 1~2 个节点当 seed，各节点 `seeds` 列表跨片互填。
- **错峰上线**：节点同时 `start()` 会同时向 seed 注册/同步，容易把 seed 打满、收敛失真；按每 100~200ms 上 10 个的节奏加入。
- seed 宕机自愈链路：心跳连续 `failRemoveCount` 次失败剔除该节点 → 全部 seed 失联则降级 gossip + ELEC 选举 → seed 恢复后自动切回快速路径。

调优参数（`ScatterSetting`，括号内为缺省值）：

| 参数 | 缺省 | 说明 |
|---|---|---|
| `autoDiscovery` | true | 自动发现开关（与 `seeds` 二选一，`seeds` 优先）；false 且无 seeds 时退化为独立节点 |
| `subnet` | 空（自动推断） | tcp 自动发现网段（如 `192.168.1.0/24`），为空时默认本机非回环 IPv4 所在网段 |
| `multicastGroup` | 239.255.0.1 | udp 自动发现多播组地址（协议为 udp 时生效） |
| `autoDiscoveryIntervalMillis` | 30000 | 发现/同步轮询间隔，大规模可适当调大 |
| `heartbeatIntervalMillis` | 30000 | 心跳间隔；调小加快故障检测，但流量增大 |
| `failRemoveCount` | 3 | 连续失败达到该次数才剔除节点 |
| `gossipTargetCount` | 4 | 降级 gossip 每轮交换的目标节点数 |
| `timeoutMillis` | 2000 | 单次同步/心跳超时 |
| `persistenceEnabled` | true | 成员表本地持久化，重启后免重新发现 |
| `dnsZone` | 空 | DNS 服务发现 zone（如 `scatter.local`），非空启用 DNS 发现；SRV 名 `_scatter-<groupId>._tcp.<zone>` |
| `dnsServerAddress` | 空 | 解析器定向查询的 DNS 服务器（`host` 或 `host:port`），空走系统解析链路 |
| `dnsResolverName` | jndi | 解析器 SPI 名（内置 `jndi`，可扩展 dnsjava/netty-dns/doh） |
| `dnsTtl` | 30 | 发布自身 SRV/A/TXT 记录的 TTL（秒） |

### 7.5 下载（`network.download`）

```java
import com.chua.common.support.network.download.Downloader;
import com.chua.common.support.network.download.DownloadResult;

DownloadResult r = Downloader.create()
        .url("https://example.com/tool.zip")
        .target(Path.of("./downloads"))
        .filename("tool.zip")
        .concurrency(4)
        .maxSpeed(20L * 1024 * 1024)     // 20MB/s
        .expectedMd5("...")              // 校验；配合 skipMd5Check(false)
        .autoExtract(true)
        .extractTo(Path.of("./tools"))
        .showProgress(true)
        .connectTimeout(10_000)
        .readTimeout(60_000)
        .header("User-Agent", "chua")
        .execute();
```

| 能力 | 说明 |
| --- | --- |
| 多线程 | `concurrency(n)` |
| 限速 | `maxSpeed(bytesPerSecond)` |
| 断点/续传 | `resumeOffset`（`DownloadConfig`） |
| 校验 | `expectedMd5` + `skipMd5Check` |
| 自动解压 | `autoExtract` + `extractTo`，内置 `zip` / `tar` / `tar.gz` / `tgz` / `gz` 解压器 |
| 代理 | `proxy(Proxy)` |
| 实现 | `DownloadService` SPI：`default`、`aria2`（需 aria2c） |

### 7.6 文件传输：FTP / FTPS（`network.ftp`）

纯 JDK 实现的 FTP 服务端与客户端（无 commons-net 等第三方依赖），支持 FTPS（显式 TLS）、主动/被动模式、匿名与账号双模式、完整目录操作与文件变更通知。

服务端：

```java
import com.chua.common.support.network.ftp.FtpConfig;
import com.chua.common.support.network.ftp.FtpServer;

FtpServer server = new FtpServer(FtpConfig.builder()
        .controlPort(2121)
        .homeDirectory("./ftp-home")        // 根目录，越界路径一律拒绝
        .anonymousEnabled(true)             // 匿名账号（只读，可开 anonymousWriteEnabled）
        .user("alice", "secret")            // 业务账号
        .passivePortRange(30000, 30100)     // 被动模式数据端口段
        .maxConnections(64)
        .sslEnabled(true)                   // FTPS：控制通道显式 TLS（AUTH TLS）
        .certPath("./cert/server.pem")      // 证书与私钥；selfSignedAuto(true) 可自动生成自签证书
        .keyPath("./cert/server.key")
        .build());
server.addChangeListener(event -> log.info("FTP 变更: {}", event));   // 文件上传/下载/删除/改名回调
server.start();
```

客户端（操作链；`FtpClient.create(host, username, password)` 可快速创建）：

```java
import com.chua.common.support.network.ftp.FtpClient;

try (FtpClient client = FtpClient.builder()
        .host("127.0.0.1").port(2121)
        .username("alice").password("secret")
        .passive(true).binary(true)         // 被动模式 + 二进制传输
        .build()) {
    client.connect();

    client.upload().local("./data/report.pdf").remote("/report.pdf").exec();
    client.download().remote("/report.pdf").local("./report-copy.pdf").exec();

    client.mkdir().path("/archive").exec();
    client.rename().from("/report.pdf").to("/archive/report-2026.pdf").exec();
    client.ls().path("/archive").exec().forEach(System.out::println);
    client.exists("/archive/report-2026.pdf");      // true
    client.size("/archive/report-2026.pdf");        // 字节数
    client.pwd();                                   // 当前目录

    client.notiOn();                                // 打开变更通知（SITE NOTI）
    String event = client.pollNotification();       // 轮询服务端文件变更事件
}
```

### 7.7 WebDAV（`network.webdav`）

`WebDavClient` 覆盖 WebDAV 核心方法集（`PROPFIND` / `GET` / `PUT` / `MKCOL` / `COPY` / `MOVE` / `DELETE` / `LOCK` / `UNLOCK`），并支持自定义方法与请求头；`WebDavServer` 提供对应服务端。

```java
import com.chua.common.support.network.webdav.WebDavClient;
import java.nio.charset.StandardCharsets;

try (WebDavClient client = WebDavClient.builder()
        .baseUrl("https://dav.example.com/remote.php/dav/files/alice")
        .credentials("alice", "secret")
        .build()) {

    client.upload("/docs/hello.txt", "你好，WebDAV".getBytes(StandardCharsets.UTF_8));
    byte[] data = client.download("/docs/hello.txt");

    client.list("/docs").forEach(r -> System.out.println(
            r.getName() + " dir=" + r.isDirectory() + " size=" + r.getContentLength()));
    client.propfind("/docs/hello.txt");             // 单资源属性（大小/类型/修改时间/ETag）

    client.copy("/docs/hello.txt", "/backup/hello.txt");
    client.move("/docs/hello.txt", "/docs/hi.txt");
    client.delete("/backup/hello.txt");

    String token = client.lock("/docs/hi.txt");     // 加锁，返回 Lock-Token
    client.unlock("/docs/hi.txt", token);

    client.request("PROPFIND", "/docs").depth("1").exec();   // 自定义方法/请求头
}
```

### 7.8 Syslog（`network.syslog`）

Syslog 日志收集：服务端接收 rsyslog / syslog-ng / 网络设备 / 业务应用发来的日志，客户端向 Syslog 服务器发送日志。传输支持 UDP（RFC 5426）与 TCP（RFC 6587，逐行分帧），报文支持 RFC 5424 / RFC 3164 双格式编解码。

服务端：

```java
import com.chua.common.support.network.syslog.SyslogConfig;
import com.chua.common.support.network.syslog.SyslogServer;
import com.chua.common.support.network.syslog.SyslogTransport;

SyslogServer server = new SyslogServer(SyslogConfig.builder()
        .bindHost("0.0.0.0")
        .port(5514)                                 // 标准端口 514，内网自用可改 5514 等
        .transport(SyslogTransport.UDP)             // UDP 或 TCP
        .maxMessageLength(8192)
        .build());
server.addListener(msg -> System.out.println(
        msg.getFacility() + "/" + msg.getSeverity() + " " + msg.getMessage()));
server.start();
```

客户端：

```java
import com.chua.common.support.network.syslog.SyslogClient;
import com.chua.common.support.network.syslog.SyslogFormat;
import com.chua.common.support.network.syslog.SyslogTransport;

try (SyslogClient client = SyslogClient.builder()
        .host("127.0.0.1").port(5514)
        .transport(SyslogTransport.UDP)
        .format(SyslogFormat.RFC5424)               // RFC5424（默认）或 RFC3164
        .appName("order-service")
        .build()) {
    client.info("订单创建成功");
    client.warning("库存低于阈值");
    client.error("支付回调失败");
}
```

- `PRI = facility × 8 + severity`：`SyslogFacility` 0-23（`KERNEL` / `USER` / `MAIL` / `DAEMON` / `LOCAL0`~`LOCAL7` 等），`SyslogSeverity` 0-7（`EMERG`→`DEBUG`，数值越小越严重）。
- 服务端解析自动识别 RFC 5424（含结构化数据 SD）与 RFC 3164；无法识别的报文按 `user.info` 兜底保留原文，不丢日志。
- UDP 无连接、开销最低（极端情况可能丢包）；TCP 逐行分帧不丢包。`SyslogClient` 实现 `AutoCloseable`：UDP 复用套接字，TCP 惰性建连、断线后自动重连。

### 7.9 TCP 长度帧客户端（`network.tcp`）

`TcpClient` 是基于「4 字节长度头 + 消息体」帧格式的同步请求-响应客户端，与 `TcpServer` 对读，RPC 层构建其上；帧内协议编解码由调用方负责。

```java
import com.chua.common.support.network.tcp.JdkTcpClient;
import com.chua.common.support.network.tcp.TcpClient;

try (TcpClient client = new JdkTcpClient()) {
    // new JdkTcpClient(poolSize, connectTimeout, readTimeout) 可调连接池与超时
    byte[] response = client.call("127.0.0.1", 9000, payload);
}
```

- `JdkTcpClient.encrypt(type, key)`：传输加密，与 `ServerSetting.encrypt` 同一套 `StreamCodec` 线格式（`aes-gcm` / `keylog`）。
- `ProtocolSniffingTcpServer`：服务端按首包嗅探协议并分发到对应处理器。
- 注意：4 字节长度头是本框架私有帧协议；对接 rsyslog 等标准文本协议请用 7.8 的 `SyslogClient`。

### 7.10 网络代理（`network.server.proxy`）

内建 HTTP、SOCKS5、TCP 透传三类代理服务端，均继承 `AbstractServer`，支持 `ServerSetting` 通用配置与过滤器。

```java
import com.chua.common.support.network.server.ServerSetting;
import com.chua.common.support.network.server.proxy.HttpProxyServer;
import com.chua.common.support.network.server.proxy.Socks5ProxyServer;
import com.chua.common.support.network.server.proxy.TcpProxyServer;
import java.net.InetSocketAddress;

ServerSetting httpSetting = ServerSetting.defaults();
httpSetting.setPort(18080);
HttpProxyServer httpProxy = new HttpProxyServer(httpSetting);       // HTTP 正向代理（含 CONNECT 隧道）
httpProxy.start();

ServerSetting socksSetting = ServerSetting.defaults();
socksSetting.setPort(1080);
Socks5ProxyServer socks5 = new Socks5ProxyServer(socksSetting);     // SOCKS5 代理
// new Socks5ProxyServer(socksSetting, "user", "pass")              // 带用户名密码认证
socks5.start();

ServerSetting tcpSetting = ServerSetting.defaults();
tcpSetting.setPort(19000);
TcpProxyServer tcpProxy = new TcpProxyServer(tcpSetting,            // TCP 透传代理
        new InetSocketAddress("10.0.0.5", 8080));                   // 本机 19000 → 后端 8080
tcpProxy.start();
```

- 动态后端：构造时传 `ProxyTargetResolver`（如 `DiscoveryProxyTargetResolver`）按连接解析目标地址，替代固定后端。
- 高吞吐场景可用 AIO 实现：`AioHttpProxyServer` / `AioTcpProxyServer`。

### 7.11 其它网络能力

| 子包 | 能力 |
| --- | --- |
| `network.sse` | `SseClient` / `JdkSseClient`、`SseConnection`、`SseEvent`、`SseListener`，SSE 长连接与事件解析；支持自动重连：指数退避（3s 起步、上限 30s）、服务端 `retry:` 字段优先（上限 60s）、`Last-Event-ID` 断点续传、仅 `5xx`/`429` 触发重连、`SseListener.onReconnect(attempt, delayMillis)` 回调 |
| `network.dns` | DNS 三件套：`DnsProvider`（记录管理/DDNS，阿里/腾讯/Cloudflare 等由 starter 实现）+ `DnsResolverProvider`（解析客户端，内置 `jndi`）+ `DnsServerProvider`（内嵌服务端，内置 `simple`），见 7.12 |
| `network.ntp` | `NtpServer` / `NtpClient`：SNTP 时间同步（RFC 2030）；客户端内置 4 个公共 NTP 服务端并支持按序故障转移，`query()`/`sync()` 无参即可用，见 7.13 |
| `network.ip` | `IpLocation`、`IpPosition`、`GeoCity`、`GeoSetting`（IP 归属地）；`ip.pool`：`IpPool`、`IpEntry`、`IpCollector`（SPI 采集器，默认 `none` 空采集器）+ `IpPoolHttpInterceptor`（HTTP 轮换拦截器），见 7.1.1 |
| `network.ssl` | `JdkCertificateProvider`、`TlsKeyLogDecoder`（TLS 解密调试） |
| `network.syslog` | Syslog 服务端/客户端：UDP/TCP 传输、RFC 5424 / RFC 3164 双格式（见 7.8） |
| `network.nlip` | NLIP（ECMA-430 / ECMA-431 HTTP 绑定）客户端：`NlipClient`、`NlipMessage`、`NlipSubMessage`、`NlipFormat`、`NlipReserved`；报文小写字段、空字段省略、字段名大小写无关解析；覆盖官方 `add_*` / `extract_*` 方法面，会话令牌自动续传，非 2xx 抛 `NlipException`（含状态码与对端正文） |
| `network.sip` | `SipServer`、SIP 压缩器 |
| `network.rpc` | `RpcClient` / `RpcServer`（`native`）、`RpcInvoker` |
| `network.invoker` | HTTP / IPC / RPC 统一调用器 |
| `network.tunnel` | 内网穿透隧道抽象 |
| `network.filepush` | 文件推送 |
| `network.voice` | 语音通道 |
| `network.bench` | `HttpBench` HTTP 压测 |

本模块未包含、但常与网络能力搭配使用的兄弟模块：

| 能力 | 所在模块 | 入口 |
| --- | --- | --- |
| SMB 文件共享 | `utils-support-network-parent/utils-support-smb-starter` | `SmbClient` / `SmbServer` / `SmbFileStorage` |
| SSH / SFTP / 隧道 | `utils-support-network-parent/utils-support-ssh-starter` | `SshClient` / `SftpClient` / `SshServer` / `SshTunnel` |
| 操作系统系统日志采集 | `utils-support-network-parent/utils-support-syslog-starter` | `SystemLogProvider`（journald / Windows Event Log / macOS unified log；区别于 7.8 的网络 Syslog 协议） |

### 7.12 DNS：记录管理、解析客户端与内嵌服务端（`network.dns`）

`network.dns` 提供 DNS 三件套，记录模型统一为 `DnsRecord`：

- **`DnsProvider`**：记录管理（SPI，按服务商路由：`cloudflare` / `dnspod` / `aliyun` 等），解析记录的增、删、查——典型场景是 **DDNS**（出口 IP 变化后自动更新 A 记录）与 **ACME DNS-01 验证**（给 `_acme-challenge` 挂 TXT 记录）；
- **`DnsResolverProvider`**：解析客户端（SPI），把域名解析为记录集；
- **`DnsServerProvider`**：内嵌 DNS 服务端（SPI），内存 zone 应答查询。

```java
import com.chua.common.support.network.dns.DnsConfig;
import com.chua.common.support.network.dns.DnsProvider;
import com.chua.common.support.network.dns.DnsRecord;
import java.util.List;

DnsProvider dns = DnsProvider.create("cloudflare")
        .config(DnsConfig.builder()
                .token("xxx")
                .zoneName("example.com")
                .build());

// DDNS：把最新出口 IP 写入 A 记录
dns.addRecord(DnsRecord.builder()
        .type("A")
        .name("home.example.com")
        .content("203.0.113.7")
        .ttl(120)
        .build());

// 查询与删除
List<DnsRecord> records = dns.listRecords("home.example.com", "A");
dns.removeRecord(DnsRecord.builder().type("A").name("home.example.com").build());
```

#### 解析客户端：`DnsResolverProvider`（SPI）

面向「查询」场景：把域名解析为记录集（A/AAAA/TXT/CNAME/MX/SRV/NS/SOA/PTR），与 `DnsProvider`（记录管理）互补。内置 `jndi` 实现（JDK 自带 `com.sun.jndi.dns.DnsContextFactory`，零第三方依赖）；可按需扩展 `dnsjava` / `netty-dns` / `doh`（DNS over HTTPS）等实现。

```java
import com.chua.common.support.network.dns.DnsResolverProvider;

DnsResolverProvider resolver = DnsResolverProvider.create("jndi")
        .config(DnsConfig.builder()
                .baseUrl("dns://223.5.5.5")   // 可选，缺省走系统解析链路
                .timeoutMs(3000)
                .build());

List<DnsRecord> a = resolver.resolveA("example.com");               // A 记录
List<DnsRecord> srv = resolver.resolveSrv("_scatter._tcp.example.com");
String ip = resolver.resolveFirst("example.com", "AAAA");           // 首条内容，无记录为 null
```

#### 内嵌 DNS 服务端：`DnsServerProvider`（SPI）

在 JVM 内启动一个 DNS 服务器（默认 UDP 53，`port(0)` 系统分配），内存 zone 应答 A/AAAA/TXT/CNAME/MX/NS/SOA/SRV 查询；内置 `simple` 轻量实现（`SimpleDnsServer`），零第三方依赖。记录按 `name + type + content` 去重（RRset 语义）：同名同型不同 content 共存、重复发布幂等——7.4 的 scatter 多节点共用同一 SRV 名即依赖此行为；`removeRecord(record)` 按 content 精确删单条，`removeRecord(name, type)` 删该名下该类型全部。典型用途：测试环境模拟 DNS、配合 7.4 的 scatter DNS 服务发现、本地解析实验。完整递归解析仍建议部署 CoreDNS / BIND / PowerDNS。

```java
import com.chua.common.support.network.dns.DnsServerProvider;

try (DnsServerProvider server = DnsServerProvider.create("simple")
        .port(5353)                                          // 标准 DNS 为 53，测试可用高端口
        .config(DnsConfig.builder().zoneName("test.local").build())) {
    server.addRecord(DnsRecord.builder().name("app.test.local").type("A")
            .content("127.0.0.1").ttl(30).build());
    server.addRecord(DnsRecord.builder().name("_api._tcp.test.local").type("SRV")
            .content("0 1 8080 app.test.local").ttl(30).build());
    server.start();
    System.out.println("dns server port=" + server.getPort());
    // 配合解析器定向查询：resolver.config(DnsConfig.builder().baseUrl("dns://127.0.0.1:5353").build())
}
```

Java 侧做「域名解析」的常见方式（按需选择）：

| 方式 | 适用 | 说明 |
| --- | --- | --- |
| `InetAddress.getByName(...)` | 一般业务 | JDK 内置，走操作系统解析器（hosts → 系统 DNS），结果有 JVM 内缓存（`networkaddress.cache.ttl`，默认 30s），不能指定 DNS 服务器 |
| JNDI DNS（`com.sun.jndi.dns.DnsContextFactory`） | 指定服务器查询 | JDK 自带，可对任意 DNS 服务器发 A / MX / TXT 等查询 |
| dnsjava | 功能最全 | 可指定服务器、支持全部记录类型、动态更新（RFC 2136）、区域传送；在其上也可搭权威 DNS 服务端 |
| Netty `netty-codec-dns` | 高性能 / 异步 | 协议编解码 + `DnsNameResolver`，可做 DNS 代理、DNS over TLS / HTTPS |

> 完整递归解析建议直接部署 CoreDNS / BIND / PowerDNS；本模块 `network.dns` 覆盖「记录管理（DDNS）+ 解析客户端 + 内嵌权威服务端（轻量）」三件套。

---

### 7.13 时间同步：NTP / SNTP（`network.ntp`）

SNTP 服务端与客户端（RFC 2030，48 字节报文，手写编解码，零第三方依赖）。标准 NTP 端口为 UDP 123（绑定需相应权限），测试/受限环境可配置高端口。

**SNTP 与 NTP 的关系**：RFC 4330 明确两者**报文格式完全相同**（都是 48 字节），差异只在客户端状态机——NTP 有滤波/时钟纪律/多源选择，SNTP 是「一问一答即算偏移」。本模块的 `NtpClient` 正是 SNTP 客户端（一问一答 + 四时刻算 offset/delay），`NtpServer` 是 SNTP 应答端，因此不另设 `SntpClient` 类。`NtpClient` 的 `maxOffsetMillis`（默认 1000ms）用于巡检结果判定，不改系统时钟；真正写入系统时钟用 `TimeUtils.syncTime()` 的无参或单地址入口，两者都直接对齐当前服务器。集群场景由每台服务器各自调用 `syncTime(...)`，指向同一时间源。

```java
import com.chua.common.support.network.ntp.NtpClient;
import com.chua.common.support.network.ntp.NtpConfig;
import com.chua.common.support.network.ntp.NtpServer;

// 服务端：标准端口 123；测试用高端口 5123，port(0) 系统分配（启动后 getBoundPort() 取实际值）
NtpServer server = new NtpServer(NtpConfig.builder()
        .port(5123)
        .stratum(2)            // 层级：1=主时钟（GPS/原子钟），2 起为次级同步源
        .referenceId("LOCL")   // 层级 1 时的参考时钟 ASCII 助记符
        .build());
server.start();

// 客户端 A：不传地址，走内置默认服务端（按序故障转移）
try (NtpClient client = new NtpClient()) {
    NtpClient.NtpResult r = client.sync();       // 全部候选都失败才抛 IOException
    if (r.isRefused()) {
        System.out.println("拒绝校准：" + r.getReason());
    } else {
        System.out.println("offset=" + r.getOffsetMillis() + "ms, rtt=" + r.getDelayMillis() + "ms");
    }
}

// 客户端 B：指定地址与端口（一次查询同时得到偏移与往返时延）
try (NtpClient client = new NtpClient(NtpConfig.builder().timeoutMillis(3000).build())) {
    NtpClient.NtpResult r = client.query("127.0.0.1", 5123);
    System.out.println("offset=" + r.getOffsetMillis() + "ms"
            + ", rtt=" + r.getDelayMillis() + "ms"
            + ", stratum=" + r.getStratum());
} finally {
    server.close();
}
```

**内置默认服务端**：`NtpConfig.DEFAULT_SERVERS` = `ntp.aliyun.com`、`cn.pool.ntp.org`、`time.windows.com`、`pool.ntp.org`（国内可达性优先、覆盖多运营方）。`NtpClient.query()` / `sync()` / `queryOffset()` 无参入口按该顺序逐个尝试，某台不可达或响应非法自动换下一台，全部失败才抛异常并列出每台失败原因。定制方式：`servers(...)` 整体替换，或 `additionalServers(...)` 追加在默认之后（合并时去重、忽略空白项；两者都为空则回落默认）。

偏移/时延按 RFC 2030 四时刻计算：`offset = ((t1-t0)+(t2-t3))/2`，`delay = (t3-t0)-(t2-t1)`。服务端只做应答（originate=请求 transmit，receive/transmit 用服务端时钟），不主动向上游同步。`NtpClient` / `NtpServer` 均实现 `network.client.Client`（与 `network.server.Server` 成对），`close()` 幂等。

**真正校时用 `TimeUtils`**（`com.chua.common.support.utils.TimeUtils`）：

```java
import com.chua.common.support.utils.TimeUtils;

long offset = TimeUtils.ntpOffset();                    // 只读查询，走内置 NTP 池
long applied = TimeUtils.syncTime();                 // 写入：直接对齐系统时钟
long applied2 = TimeUtils.syncTime("ntp.aliyun.com");// 写入：指定服务器
long applied3 = TimeUtils.syncTime("10.0.0.5:123");  // 写入：指定服务器与端口
```

Windows 通过 JDK FFM 直调 `kernel32!SetSystemTime`（毫秒精度，避免拉起 PowerShell 的秒级 `Set-Date`）；Linux 调 `date --set=...`，macOS 调 `sudo -n date -u ...`。三种方式都需要管理员/root 权限。回读校验直接读操作系统时钟，因为 `System.currentTimeMillis()` 在系统时钟变更后不会立即同步。

### 7.14 NLIP 客户端（`network.nlip`）

NLIP（ECMA-430 报文 / ECMA-431 HTTP 绑定）：一次 `POST` 收发一个报文信封，顶层由 `format` + `subformat` + `content` 定位主内容，`submessages` 承载附加片段（文本、令牌、结构化数据、二进制、位置、错误、泛化）。会话无状态续接：客户端会把对端返回的会话令牌（`format=token`、`subformat=conversation`）记住，后续报文未自带时自动补上。

```java
import com.chua.common.support.network.nlip.NlipClient;
import com.chua.common.support.network.nlip.NlipMessage;

import java.util.Map;

// 完整端点（含 /nlip），或 host+port 自动拼 http://host:port/nlip
try (NlipClient client = NlipClient.create("http://127.0.0.1:8000/nlip")) {
    NlipMessage request = NlipMessage.createText("你好");
    request.addJson(Map.of("locale", "zh-CN"));        // subformat=JSON
    request.addAuthenticationToken("sk-...");          // 首轮鉴权，重复添加会被忽略

    NlipMessage reply = client.send(request);
    System.out.println(reply.extractText(null));       // 所有 text 片段按空格拼接
    System.out.println(reply.extractConversationToken());
}
```

| 类型 | 职责 |
| --- | --- |
| `NlipClient` | `create(url)` / `create(host, port)` / `builder()`；`send` 走 `HttpClientFactory` 建造器，默认连接 10s、读取 120s（对齐参考实现），非 2xx 抛 `NlipException`（带状态码与对端正文）；`close()` 不释放共享执行器 |
| `NlipMessage` | 信封本体与 `create*` 工厂；`addText` / `addJson` / `addToken` / `addBinary` / `addImage` / `addLocation*` / `addErrorCode` / `addErrorText` / `addGeneric`；`extractField*` / `extractText` / `extractToken` / `extractConversationToken` / `extractAuthenticationToken` / `findLabeledSubmessage`；`toJson` / `toDict` / `fromJson` |
| `NlipSubMessage` | 单个附加片段；`extractField` 的 `subformat` / `label` 传 null 表示任意，`format` 必须相等 |
| `NlipFormat` | schema 六个取值 + 参考实现扩展的 `error`；`from` / `normalize` 大小写无关 |
| `NlipReserved` | `conversation` / `authentication`（前缀判定）与 `control`（等值判定）、`suffixOf` 取保留后缀 |

三条口径与参考实现一致但已修正其缺陷：错误码（`subformat=code`）与错误描述（`subformat=text`）是两个方法；`findLabeledSubmessage(null)` 返回 null 而不抛空指针；`extractConversationToken(label)` 保留 label 参数。报文序列化省略空字段（对齐 `exclude_none`），解析大小写无关。

---

## 8. 任务与流程

### 8.1 调度（`task.scheduler`）

```java
import com.chua.common.support.task.scheduler.TimeScheduler;
import java.util.concurrent.TimeUnit;

TimeScheduler scheduler = TimeScheduler.of();

ScheduledTask t1 = scheduler.scheduleCron("nightly", () -> sync(), "0 0 2 * * ?");
ScheduledTask t2 = scheduler.scheduleFixedRate("poll", () -> poll(), 10, TimeUnit.SECONDS);

scheduler.isRunning("poll");
scheduler.cancel("poll");
scheduler.shutdown();
```

底层 `SchedulerProvider`（JDK 实现）+ `Trigger`（`Cron` / `Fixed` / `Simple`），`CronExpression` 内置解析。

### 8.2 流程（`task.flow`）

本模块只定义流程契约与节点模型，**执行实现位于 `utils-support-flow-starter`**：

- `Flow`：注册节点、`createGraph()`、`exportJson()` / `importJson()`（与前端 ReFlow 画布格式一致）。
- `FlowGraph` / `FlowInstance` / `FlowContext` / `FlowTrace`。
- 内置节点：`StartNode`、`EndNode`、`ConditionNode`、`TransformNode`、`LogNode`、`HttpCallNode`、`SpiderNode`。
- `FlowJson`、`FlowDefinition`、`FlowProps`、`FlowNodeRegistry` 负责序列化与节点登记。

> 旧版 `com.chua.common.support.orchestrator.Orchestrator` 已移除，请改用 flow-starter。

### 8.3 管道与重试（`task.pipeline`、`task.retry`、`task.cooldown` 等）

| 子包 | 能力 |
| --- | --- |
| `pipeline` | 管道编排（30 个类型） |
| `lazy` | Lazy 聚合任务（短窗口按 id + event + 幂等去重排序；SPI 插件：车闸/门禁事件插件 + map/json/bean 数据转换器） |
| `retry` | 重试策略与退避 |
| `cooldown` | 冷却/节流 |
| `deduplicate` | 去重（内存实现） |
| `backup` / `restore` | 备份恢复 |
| `script` | 脚本任务（Java、Python 提供者） |
| `classifier` | 任务分类 |
| `message` | 任务消息 |
| `taskrunner` | 结构化执行器 |
| `async` / `timer` / `branch` / `loader` | 异步、定时器、分支、加载器 |

### 8.4 分布式任务（`taskdistribution`）

`TaskManager`（内存/持久存储）+ `TaskStore`（`FileTaskStore` / `InMemoryTaskStore`）+ `DispatcherProvider` + `TaskExecutor` SPI。

```java
import com.chua.common.support.taskdistribution.manager.TaskManager;
import com.chua.common.support.taskdistribution.store.FileTaskStore;
import com.chua.common.support.taskdistribution.task.Task;

TaskManager manager = new TaskManager();
manager.setStore(new FileTaskStore("./tasks"));
manager.addStateListener(new TaskStateListener() {
    @Override
    public void onStateChanged(String id, TaskStatus from, TaskStatus to) {
        log.info("{}: {} -> {}", id, from, to);
    }
});

Task<String> task = Task.<String>builder()
        .taskId("t-1")
        .taskType("demo")
        .payload("hello")
        .build();

manager.addTask(task, result -> onDone(result));
manager.pause("t-1");
manager.resume("t-1");
manager.cancel("t-1");
manager.getAllTasks();      // List<TaskView>
manager.recover();          // 重启后恢复
manager.cleanCompleted();
```

### 8.5 流水线（`task.pipeline`）

与 `task.flow`（图编排、可导出 JSON）不同，`Pipeline` 是**任务级**的顺序/分支/并行执行器，自带 WAL 与恢复。

```java
import com.chua.common.support.task.pipeline.builder.PipelineBuilder;
import com.chua.common.support.task.pipeline.core.Pipeline;
import com.chua.common.support.task.pipeline.core.PipelineContext;

Pipeline pipeline = PipelineBuilder.newBuilder("order")
        .task("validate", ctx -> { validate(ctx.getCurrentData()); return null; })
        .taskEnd()
        .decision("check", ctx -> ctx.getCurrentData() != null ? "process" : "error")
        .task("process", ctx -> { process(ctx.getCurrentData()); return null; })
        .taskEnd()
        .task("error", ctx -> { log.warn("invalid"); return null; })
        .taskEnd()
        .onStart(ctx -> log.info("start"))
        .onComplete(ctx -> log.info("done"))
        .onError((ctx, e) -> "error")     // 返回恢复节点；null = 终止
        .build();

PipelineContext<String> ctx = pipeline.execute("payload");
ctx.getHistory();
```

| 能力 | 说明 |
| --- | --- |
| 节点 | `StartNode`、`EndNode`、`TaskNode`、`DecisionNode`、`ForkNode`、`ParallelNode`、`SubPipelineNode` |
| 动态路由 | `task` 返回节点 id 即跳转；`RouteStrategy` 控制目标不存在时的行为 |
| 并行/分叉 | `Parent`/`Fork` 定义 + `ForkErrorStrategy` |
| 异步 | `pipeline.executeAsync(input)` 返回 `Mono<PipelineContext<T>>` |
| 事件 | `PipelineListener`、`LoggingListener` |
| 持久化 | `PipelineWal` 记录执行进度，支持恢复 |
| JSON | `PipelineJsonParser`、`PipelineBuilder.fromJson(json)` |

### 8.6 备份与恢复（`task.backup`）

`BackupManager` 是备份/恢复的统一入口：文件备份、目录轮询备份、增量备份、数据库逻辑备份与恢复、备份校验、历史与过期清理。`BackupProvider` 是策略 SPI（当前注册 `database`）；`daily` / `directory` / `polled` 由 `BackupManager` 回退到内置实现，不依赖 SPI 登记。

```java
import com.chua.common.support.task.backup.BackupConfig;
import com.chua.common.support.task.backup.BackupManager;
import com.chua.common.support.task.backup.BackupResult;
import java.nio.file.Path;

BackupConfig config = BackupConfig.builder()
        .backupDir(Path.of("/data/backup"))
        .sourceDir(Path.of("/data/app"))
        .retentionDays(30)          // 默认 30 天
        .compressArchives(true)     // 昨日备份自动 ZIP
        .includePattern("**/*.json")
        .build();

BackupManager manager = new BackupManager();
BackupResult result = manager.backupDirectory(config);
if (!result.isSuccess()) {
    throw new IllegalStateException(result.getErrorMessage());
}
System.out.println(result.getFileCount() + " files / " + result.getTotalSize() + " bytes");
```

数据库逻辑备份走纯 JDBC（`DatabaseMetaData` 读表结构与主键，导出 `CREATE TABLE` + `INSERT`），不依赖原生 dump 工具或 Spring DataSource：

```java
import com.chua.common.support.task.backup.DatabaseBackupConfig;
import java.util.Set;

DatabaseBackupConfig db = DatabaseBackupConfig.builder()
        .jdbcUrl("jdbc:mysql://127.0.0.1:3306/monitordb")
        .username("root")
        .password("secret")
        .backupDir(Path.of("/data/backup"))
        .includeTables(Set.of("sys_user"))   // 空集 = 全部表
        .consistentSnapshot(true)            // 单连接事务保证多表同快照
        .writeManifest(true)                 // 写 SHA-256 清单，供恢复前校验
        .build();
manager.backupDatabase(db);
```

| 能力 | 入口 |
| --- | --- |
| 指定策略 / 增量 / 目录 / 轮询目录 | `backup(config, type)`、`backupIncremental(config, lastBackupTime)`、`backupDirectory`、`backupPolledDirectory` |
| 数据库备份与恢复 | `backupDatabase(DatabaseBackupConfig)`、`backupTables(TableBackupConfig)`、`restoreDatabase(DatabaseRestoreConfig)`、`preflightRestore` / `dryRunRestore` |
| 文件恢复 | `restore(RestoreConfig)`、`restoreLatest`、`restoreByDate(config, date)`、`listAvailableDates` |
| 校验与运维 | `verifyBackup(path)`、`history(store, limit)`、`cleanExpired(config)`、`listBackups(config)` |

- 恢复前可用 `preflightRestore` / `dryRunRestore` 做只读预检；`RestoreConfig.overwrite` 默认 `true`，`deleteAfterRestore` 默认 `false`。
- `DatabaseBackupConfig.remote` 配置后，备份文件经 `BackupUploader` SPI 上传；SFTP 实现由 `utils-support-ssh-starter` 提供（SPI 名 `sftp`），未引入时跳过远端上传、本地备份不受影响。
- 数据库备份默认开启 `consistentSnapshot` 与 `writeManifest`；`fetchSize=0` 表示不设置，MySQL 真流式导出需显式设为 `Integer.MIN_VALUE`。
- `includeData=false` 只导出建表语句、不写数据行（结构备份）；备份前可用 `new JdbcDatabaseBackupProvider().listTables(config)` 按同一 include/exclude 规则预览表清单。

#### 原生工具与 JDBC 兜底（`DatabaseBackupDispatcher`）

`BackupManager` 内部固定持有一个 `DatabaseBackupDispatcher`，数据库级与表级备份都由它按 JDBC URL 选实现：

| SPI | 名称 | 注册 key → 实现 |
| --- | --- | --- |
| `task.backup.DatabaseBackupProvider` | `database-backup` | `mysql` → `MysqlDatabaseBackupProvider`、`postgresql` → `PostgresqlDatabaseBackupProvider`、`sqlserver` → `SqlServerDatabaseBackupProvider`、`h2` → `H2DatabaseBackupProvider`、`sqlite` → `SqliteDatabaseBackupProvider`、`jdbc` → `JdbcDatabaseBackupProvider` |
| `task.backup.TableBackupProvider` | `table-backup` | 同上 6 个 key（`JdbcDatabaseBackupProvider` 同时实现两个契约） |

- **选型规则**：`backupMode`（默认 `auto`）为 `jdbc` 时直接走 JDBC；否则按 `supports(jdbcUrl)` + `available(toolConfig)` 过滤掉 `jdbc` 后取 `order()` 最大的原生实现。
- **自动兜底**：原生实现未命中、返回失败或抛异常时回落 `JdbcDatabaseBackupProvider`，结果标 `mode=jdbc`、`fallback=true`、`fallbackReason`（`BackupResult` 字段）。**恢复不做自动兜底**——原生恢复失败可能已写入一半，`restoreDatabase` 当前统一走 JDBC。
- **各库原生能力边界**：MySQL `mysqldump`（库级 + 表级，密码走 `MYSQL_PWD`）、PostgreSQL `pg_dump -Fp`（库级 + `-t` 表级，密码走 `PGPASSWORD`）、SQL Server `sqlcmd BACKUP DATABASE`（**仅同机**，产物 `.bak`，远程实例由 `supports` 直接排除；表级无原生等价命令，走 JDBC）、H2 `SCRIPT TO`、SQLite `VACUUM INTO`（两者都是库级文件快照，表级走 JDBC）。
- **工具目录**：`DatabaseToolConfig.binDir` 指定；未配置走 PATH。`.sqlite` 与 `.sql` 同为数据库备份产物，归档/清理/校验必须同时识别。

表级备份用 `TableBackupConfig`：只额外限定表清单（`tables`），连接、输出目录、保留与历史配置复用 `DatabaseBackupConfig`；清单为空直接返回失败，**不做全库备份**。

```java
import com.chua.common.support.task.backup.TableBackupConfig;

TableBackupConfig tables = TableBackupConfig.builder()
        .database(db)                                  // 复用上面的 DatabaseBackupConfig
        .tables(Set.of("sys_user", "sys_role"))         // 空集 = 调用方错误
        .build();
BackupResult tableResult = manager.backupTables(tables);
System.out.println(tableResult.getMode() + " fallback=" + tableResult.isFallback());
```

### 8.7 Lazy 聚合任务门户（`task.lazy`）

`TaskPortal` 是唯一入口：短时间窗口内接收高频原始数据（如车闸/门禁推送），经 SPI 数据转换插件转成标准数据，再经事件插件得到 `id`、`event`、幂等键，按 `id + event + 幂等键` 去重并按事件时间升序输出唯一记录。插件化：`LazyEventPlugin`（内置 `barrier-gate` 车闸、`access-control` 门禁）、`LazyDataConverter`（内置 `map`/`json`/`bean`），新增插件实现契约 + `@Spi("name")` + `META-INF/extensions/<接口全限定名>` 索引即可。

```java
import com.chua.common.support.task.lazy.LazyRecord;
import com.chua.common.support.task.lazy.LazyTask;
import com.chua.common.support.task.lazy.TaskPortal;

// 一次性聚合：短时间突发数据 -> 有序唯一记录
List<LazyRecord> records = TaskPortal.aggregate("barrier-gate", rawMapsOrJson);

// 持续接收 + 窗口到期自动回调
try (LazyTask task = TaskPortal.lazy("access-control")
        .window(Duration.ofMillis(500))
        .onBatch((taskId, batch) -> persist(batch))
        .open()) {
    task.add(raw);
}
```

- 去重：窗口内同一 `id + event + 幂等键` 只保留首条；幂等键缺省由插件取外部事件 ID，缺失则取标准字段 JSON 摘要。
- 排序：事件时间升序，同时间按到达顺序；默认手动 `flush()`/`peek()`，配置 `onBatch` 后自动窗口刷新（窗口自首条记录起算）。
- 上限：`maxRecords(n)` 达到上限时，有监听器自动轮转输出旧批次，无监听器抛 `IllegalStateException` 提示先 `flush()`；单条坏数据计入 `stats().failed()` 并跳过。

**编排任务集成**（Flow / Pipeline / TaskRunner 共用 `LazyAggregationConfig`，节点类型 `lazyAggregate`）：

```java
// 1) Flow：JSON 或程序式编排；props 支持 plugin/converter/windowMillis/maxRecords/inputAttribute/outputAttribute
String json = "{\"id\":\"agg-flow\",\"nodes\":["
        + "{\"id\":\"start\",\"type\":\"start\"},"
        + "{\"id\":\"agg\",\"type\":\"lazyAggregate\",\"props\":{\"plugin\":\"barrier-gate\",\"windowMillis\":500,\"inputAttribute\":\"records\",\"outputAttribute\":\"out\"}},"
        + "{\"id\":\"end\",\"type\":\"end\"}],"
        + "\"edges\":[{\"from\":\"start\",\"to\":\"agg\",\"label\":\"\"},{\"from\":\"agg\",\"to\":\"end\",\"label\":\"\"}]}";
Flow flow = com.chua.flow.support.FlowEngine.parseJson(json);

// 2) Pipeline：编程式节点或 JSON 流水线节点（type=lazyAggregate/lazyTask/lazy）
Pipeline pipeline = PipelineBuilder.fromJson("{\"id\":\"p\",\"nodes\":[{\"id\":\"agg\",\"type\":\"lazyAggregate\",\"params\":{\"plugin\":\"access-control\"}}]}").build();

// 3) TaskRunner DAG：LazyRunnerAction 作为任务节点，支持 inputNode 读前序结果、dependsNode 数据依赖
TaskRunner.of("barrier").policy(CompletionPolicy.allSuccess())
        .task("prepare", ctx -> raws)
        .task("agg", LazyRunnerAction.of(Map.of("plugin", "barrier-gate", "inputNode", "prepare")))
        .dependsNode("prepare")
        .executeSync(null);
```

- 输入选择：`inputNode`（Pipeline 取 `getNodeOutput` / TaskRunner 取 `ctx.get(nodeId)`）、`inputAttribute`（上下文属性；Flow 的 `run(params)` 入参写入属性而非当前数据）、否则 Flow 取 `getData()`、Pipeline 取 `getCurrentData()`、TaskRunner 取 `getInput()`。
- 输出：记录写回当前数据/节点结果（供下游消费），`outputAttribute` 非空时同步写上下文属性。
- JSON 流程的边 `label` 要显式给空串或 `true`/`false`（缺 label 会反序列化为 null，不会被当作顺序边）。

---

## 9. AI

### 9.1 ChatClient

`ai.chat.ChatClient` 是统一对话门面，provider 由 SPI 决定（`openai`、`claude`、`gemini`、`deepseek`、`zhipu`、`qwen` 等由 `cloud-parent` 各模块注册）。

```java
import com.chua.common.support.ai.chat.ChatClient;
import com.chua.common.support.ai.chat.ChatClientSetting;

ChatClient client = ChatClient.create("openai", "sk-xxx");

String answer = client
        .model("gpt-4o-mini")
        .system("你是一名严谨的工程师")
        .temperature(0.7)
        .maxTokens(2048)
        .chatSync("解释一下 WAL");

// 带用量
ChatSyncResponse r = client.chatSyncWithResponse("你好");
r.getText();
r.getUsage();

// 流式
client.chat("讲个故事", resp -> {
    switch (resp.getState()) {
        case START -> System.out.println("[start]");
        case STREAMING -> System.out.print(resp.getContent());
        case STOP -> System.out.println("\n[done]");
        case ERROR -> System.err.println(resp.getErrorMessage());
    }
});

// 异步
client.chatAsync("hi").thenAccept(resp -> System.out.println(resp.getText()));

client.close();
```

链式能力（均已验证）：`provider`、`model`、`system`、`temperature`、`maxTokens`、`topP`、`stop`、`seed`、`responseFormat`、`thinking` / `thinkingEffort`、`smartSearch`、`tools` / `tool` / `toolChoice`、`skill` / `skillPrompt`、`addImage`、`addAttachment` / `addAttachmentUrl`、`addUserHistory` / `addAssistantHistory` / `history`、`session` / `newChat`、`extraBody` / `extraHeaders`、`authScheme`。

扩展能力：`generateImage(...)` / `generateImage()`（`ImageGenerationSpec`）、`generateVideo(...)` / `generateVideo()`（`VideoGenerationSpec`）、`models()` / `listModels()` / `modelPricing()`、`indicator()`（模型指标端点）、`probe()`（中转站真伪探测）。

**兜底规则**：provider 未注册且设置了 `baseUrl` 时，自动按 OpenAI 兼容协议走 `openai` 扩展。

配套 SPI：`ChatClient`（`memory` 内置）、`EmbeddingClient`（`memory`）、`RagClient`（`memory` + `local` 上传）、`TextSplitterProvider`（`sentence`）、`RuleBuilder`（`native`）、`ProgressEstimator`（5 种进度估算）。

### 9.2 其它 AI 子包

| 包 | 能力 |
| --- | --- |
| `ai.agent` | Agent 定义、工具调用、执行循环 |
| `ai.rag` | 检索增强、切分、上传 |
| `ai.embedding` | 向量化 |
| `ai.mcp` | MCP 协议客户端/服务端模型 |
| `ai.skill` | 技能（提示词注入 + SkillManager） |
| `ai.decision` | 决策问答协议 |
| `ai.feature` / `ai.probe` / `ai.calibration` / `ai.branch` | 特征、探测、校准、分支 |
| `ai.audio` / `ai.image` / `ai.video` / `ai.generation` | 音频、图像、视频生成 |
| `ai.memory` / `ai.context` / `ai.runtime` | 记忆、上下文、运行时 |
| `ai.rule` / `ai.translate` / `ai.bot` | 规则、翻译、机器人 |

#### 工具结果图片门户

`ai.chat.ToolOutputImageHandler`（SPI，`@Spi` 名称见 §14）决定 `function_call_output` 里的 `input_image` 怎么投递，不让客户端写死某家网关的限制：

```java
import com.chua.common.support.ai.chat.ToolOutputContent;
import com.chua.common.support.ai.chat.ToolOutputImageHandler;

ToolOutputImageHandler handler = ToolOutputImageHandler.create();       // 默认 text
// 指定实现：ToolOutputImageHandler.create("follow-up-user")

ToolOutputContent.Parsed parsed = ToolOutputContent.parse(rawToolOutput);   // 文本 + 图片部件
ToolOutputImageHandler.Result adapted = handler.adapt(
        new ToolOutputImageHandler.Context("web_search", callId, parsed.text(), parsed.images(), model));
String text = adapted.text();          // 工具结果正文（图片可能已被改写/摘出）
boolean inline = handler.supportsInlineImage();
```

| 实现（SPI 名） | 行为 | 适用 |
| --- | --- | --- |
| `text`（默认，`@SpiDefault`，`TextToolOutputImageHandler`） | 图片改写成文字占位，工具结果只留文本 | 只接受文本 content parts 的网关（如报 `function_call_output only supports text content parts` 的服务） |
| `follow-up-user`（`FollowUpToolOutputImageHandler`） | 工具结果只留文字，图片移到紧随的 user 消息 | 模型能吃图但不接受在工具结果里内联 |
| `inline`（`InlineToolOutputImageHandler`） | 保留 `input_image` parts | 已确认上游支持工具结果内联图片的模型 |

- 配置项 `-Dplugin.ai.tool-output-image.handler=<name>`；**未配置或名称未注册回落 `text`**，SPI 索引缺失时直接实例化默认实现——不能让工具结果整体发不出去。
- `ToolOutputContent.parse` 同时接受纯文本与 JSON content parts（`input_text` / `input_image`，兼容 `image_url` 字符串与对象）；纯文本走无 SPI 的快路径，解析失败按原文处理、不篡改工具输出。
- 同一门户被 `OpenAiResponsesChatClient`、`ServiceInstanceManager#responsesContentText` 与 agentscope `ChatClientModelAdapter.blocksToText` 共用；默认路径不会把 `input_image` 写进工具结果。

#### 图片 AI 检测

`AiImageDetector` 是判断“一张图是否 AI 参与”的唯一门户，默认实现 `heuristic`（元数据 + 像素统计，纯 JDK）。当前 common-starter 只注册 `heuristic`；模型实现由对应引擎 starter 注册，名称以实际 `META-INF/extensions/com.chua.common.support.ai.image.AiImageDetector` 为准，未就绪时 `available()=false`。

```java
import com.chua.common.support.ai.image.AiImageDetector;
import com.chua.common.support.ai.image.AiImageDetectResult;

AiImageDetector detector = AiImageDetector.create();        // 默认 heuristic
// 有模型实现时：AiImageDetector.create("<实际注册名>")，先检查 available()
AiImageDetectResult result = detector.detect(imageBytes);

System.out.println(result.verdict());       // AI_GENERATED / AI_EDITED / NO_AI_SIGNAL / UNKNOWN
System.out.println(result.confidence());    // LOW / MEDIUM / HIGH
System.out.println(result.aiGenerated());   // 仅 AI_GENERATED / AI_EDITED 为 true
System.out.println(result.evidence());      // 证据描述，不承载结论
```

- 只经 `create()` / `create(name)` 取实例，**不要用 `ServiceProvider#getPriority()`**：`@SpiDefault` 只保护默认路径，`getPriority()` 会按 order 选到模型实现。
- 模型实现的 `available()=false` 时 `detect()` 返回 `AiImageDetectResult.unavailable(...)`，`verdict=UNKNOWN`，不能据此判“人工创作”。
- 启发式实现 `aiProbability` 恒为 `null`（不产出校准概率）；需要概率用模型实现。
- `NO_AI_SIGNAL` 语义是“没发现 AI 痕迹”，不等于“人工创作”；上层不要把它渲染成“人工”。
- 证据字段与 C2PA/生成器识别口径见 `PhotoMetadataUtils` 源码与 `utils-support-parent-starter/AGENTS.md` 的图片 AI 检测条目。

#### Agent 运行时

`ai.agent.Agent` 是统一的 Agent 门面，具体实现由 `Agent.create(provider)` 从 SPI 取。本模块只定义契约、事件、目标状态机与配置对象；`opencode`、`langchain4j`、`agentscope` 等实现分布在 deeplearning 各 starter。

```java
import com.chua.common.support.ai.agent.Agent;
import com.chua.common.support.ai.agent.AgentResponse;
import com.chua.common.support.ai.agent.AgentStreamEvent;

import java.util.concurrent.CompletableFuture;

try (Agent agent = Agent.create("langchain4j")) {
    // 同步
    AgentResponse response = agent.run("总结这份需求");
    System.out.println(response.getOutput());

    // 异步
    CompletableFuture<AgentResponse> future = agent.runAsync("继续");

    // 流式：逐字增量 + 工具步骤 + 聚合用量
    agent.runStream("查找配置并解释").subscribe(event -> {
        if (event.getType() == AgentStreamEvent.Type.REASONING_DELTA) {
            System.out.print(event.getDelta());
        } else if (event.getType() == AgentStreamEvent.Type.TOOL_START) {
            System.out.println("[tool] " + event.getToolName());
        } else if (event.getType() == AgentStreamEvent.Type.ERROR) {
            System.err.println(event.getToolOutput());
        }
    });
}
```

`Agent.create(String)` 只按名称取实现；`create(String, Object)` 把参数传给实现构造。`Agent` 继承 `AutoCloseable`，应使用 try-with-resources 或显式 `close()`，由实现释放会话、子进程或 Harness。

#### 架构总览

```mermaid
flowchart TB
    subgraph HOST["宿主装配层 · spring-api-support-common-ai-starter"]
        FACADE["对话门面<br/>AiChatFacadeServiceImpl / SysAiAgentServiceImpl"]
        FACTORY["AgentProviderFactory<br/>SPI 解析 · 能力路由 · 降级 agentscope"]
        ROUTER["CapabilityAgentRouter<br/>按 requiredFeatures 选择实现"]
        PROFILE["AgentRuntimeProfile / AgentExecutionSettings<br/>DB 策略投影"]
        CONFIGURER["AgentExecutionConfigurer<br/>能力校验 · 记忆/状态/决策/风险装配"]
        MANAGED["ManagedAgentRuntimeFactory<br/>MCP 工具 · 技能 · 本地工具"]
    end

    subgraph CONTRACT["契约层 · utils-support-common-starter"]
        AGENT["Agent 接口<br/>run / runStream / resumeStream / answerQuestion"]
        STREAM["AgentStreamEvent<br/>REASONING_DELTA / TOOL_START / CONFIRMATION_REQUEST / COMPLETE"]
        EXT["扩展点<br/>AgentTool · SkillManager · McpManager · MemoryManager<br/>AgentBudget · AgentCancellationToken · AgentLoopGuard<br/>AgentContentGuard · AgentRiskAdjudicator · AgentOrchestrator"]
    end

    subgraph IMPL["实现层 · 3 个 SPI 注册实现"]
        AS["agentscope<br/>进程内 Java"]
        LC["langchain4j<br/>进程内 Java"]
        OS["opencode-server<br/>HTTP + SSE"]
    end

    subgraph BRIDGE["跨进程工具桥"]
        MCP["AgentToolMcpServer<br/>回环 HTTP · Bearer 一次性令牌"]
    end

    subgraph DEP["外部依赖"]
        CHAT["ChatClient<br/>对话模型"]
        DEC["DecisionsClient<br/>/v1/decisions 或 /v1/systemone"]
        RES["McpManager / SkillManager / MemoryManager"]
    end

    FACADE --> FACTORY
    FACADE --> PROFILE
    FACTORY --> ROUTER
    PROFILE --> CONFIGURER
    CONFIGURER --> MANAGED
    MANAGED --> AGENT
    CONFIGURER -->|"注入 decisionsClient + decisionConfig"| DEC
    AGENT --> AS
    AGENT --> LC
    AGENT --> OS
    ASSET["claude-code / codex-cli<br/>类保留，已移出 SPI 目录"]
    AGENT -.->|"直接构造"| ASSET
    AS --> CHAT
    LC --> CHAT
    OS --> CHAT
    AS --> RES
    LC --> RES
    AS --> DEC
    LC --> DEC
    OS -->|"权限询问 / 决策工具"| MCP
    MCP --> DEC
    OS --> DEC
    AGENT -.->|"事件流"| STREAM
    AGENT -.->|"配置"| EXT
```

图里三层职责固定：宿主只做「选实现、校验能力、装扩展」，契约层不感知具体模型或进程，实现层按运行时形态分两档（进程内 / HTTP 服务）。`claude-code` / `codex-cli` 两个原生 CLI 适配器类仍保留在 deeplearning-starter，但已从 SPI 索引移出，不再作为可选运行时。跨进程运行时无法回调宿主 JVM，进程内工具与决策工具统一经 `AgentToolMcpServer` 以 MCP 暴露。

运行时装配：

| 方法 | 作用 |
| --- | --- |
| `mode(AgentMode)` | `SINGLE` 单 Agent；`ROUTER` 由主 Agent 选子 Agent；`AUTO` 同 ROUTER 但自主决定是否委派；`PIPELINE` 子 Agent 串联；`FAN_OUT` 子 Agent 并行合并；`PLAN_AND_EXECUTE` 先规划再执行。默认 `AUTO`。 |
| `chatClient(...)` / `chatClient(agentId, ...)` | 设置全局或指定子 Agent 的对话客户端。 |
| `mcpManager(...)` / `skillManager(...)` | 设置全局或指定子 Agent 的 MCP / 技能管理器；专属优先于全局。 |
| `subAgent(AgentDefinition)` | 注册子 Agent 定义，主 Agent 的路由提示由此生成。 |
| `skill(name, description, handler)` | 注册“提示 + 处理器”式技能。 |
| `tool(AgentTool)` / `tools(List)` | 注册进程内 function-calling 工具（签名 + Schema + 处理器），同名后注册覆盖先注册；不支持进程内执行的后端必须抛 `UnsupportedOperationException`，不能静默忽略。`tools()` 只返回本进程注册项。 |
| `disableTool(String)` | 按名称从下发给模型的工具面中移除，MCP / 技能 / 后端原生工具都可关闭。 |
| `mcp(boolean)` | 关闭后不加载任何 MCP 与技能工具，退化为纯路由。 |
| `maxToolIterations(int)` | LLM → 工具 → LLM 的最大轮数，默认 5；0 或负数表示业务上不限制，但实现仍保留硬安全上限。 |
| `loopGuard(AgentLoopGuard)` | 注入死循环判定与中断信号；turn 开始 `reset()`，每次工具调用前 `recordToolCall(...)`，循环点检查 `isInterrupted()`。 |
| `interrupt()` / `isInterrupted()` | 从任意线程请求中断本轮；实现应在循环点收尾并释放资源。 |
| `memoryConfig(MemoryConfig)` | 记忆体存储路径、长度限制、总结客户端；未设置时用默认工作间文件存储。 |
| `compressionConfig(...)` | 两阶段上下文压缩：达到阈值保存基线快照并压缩，之后每 N 轮做偏差矫正；未设置不生效。 |
| `maxRetries(int)` / `retryBackoff(...)` / `retryBaseDelay(long)` / `retryConfig(...)` | 失败重试：-1 无限、0 不重试（默认）、N 次；退避支持固定、线性、指数。 |
| `plan(boolean)` / `startInPlanMode(boolean)` | 注册 Plan 工具；后者让首轮就处于只读 Plan，不产生文件写入或命令执行。 |
| `sessionId(String)` / `workspace(String)` | 会话状态键与文件/shell 工具的工作根目录。 |
| `decisionsClient(DecisionsClient)` / `decisionConfig(AgentDecisionConfig)` | 决策模型（System one / decisions 协议）与风险审批工具；调用方持有客户端，Agent 关闭时不得关闭它。不支持决策的实现必须明确拒绝非空客户端或启用配置。 |

`AgentDecisionConfig(enabled, riskAssessment, decisionTool, autoApproveHighRisk, minimumConfidence)` 只描述决策能力策略，不选择对话模型、决策模型或 Agent 执行器。`disabled()` 关闭全部能力；`defaults()` 启用风险辅助审批，保留高风险人工确认，置信度下限为 `0.8`。置信度必须为 `[0, 1]` 内的有限数。危险操作始终人工确认；客户端缺失、决策失败或证据不可靠时同样转人工确认。

支持决策的实例允许先注入客户端或先设置策略，显式策略不会因更换客户端而丢失。调用 `decisionConfig(null)` 等同于显式关闭；不同 Agent 实例的策略互不影响。主 Agent 与独立执行的子 Agent 由宿主分别装配实例配置，`AgentDefinition` 保持角色与路由描述职责，不保存渠道凭据或业务配置。

#### 决策模型：在哪起作用

`DecisionsClient` 是独立于对话模型的「有界判断」客户端：一次调用回答一组 `DecisionQuestion`，题型为 `noul`（是非）、`choice`（多选一）、`score`（有序分级），协议走 OpenAI 的 `/v1/decisions` 或 TypeSafe SystemOne 的 `/v1/systemone`。它在 Agent 里只有三个作用点，都不参与对话生成：

| 作用点 | 触发时机 | 作用 | 实现 |
| --- | --- | --- | --- |
| 决策工具 `ai_decision` | 模型主动调用 | 把上下文交给决策模型做是非/多选/分级，返回概率与置信度；**只给证据，不批准其它工具** | `DecisionsAgentTool` |
| 风险裁决 | 每次工具执行前 | 中风险交决策模型判「是否放行」；高风险默认转人工，仅 `autoApproveHighRisk=true` 才交 AI；危险级恒人工 | `DecisionsAgentRiskAdjudicator` |
| 权限提示回调 | 原生 CLI 索要审批 | Claude Code 的 `--permission-prompt-tool` 回调 → `AgentPermissionPromptTool` → 同一裁决器 → `allow` / `deny` | `AgentPermissionPromptTool` + `AgentDecisionMcp` |

接线方式按运行时形态分两类：

| 运行时 | 决策工具 | 风险裁决 |
| --- | --- | --- |
| `agentscope` / `langchain4j` | `DecisionsAgentTool.include(...)` 直接进本地工具表 | 工具执行前经 `AgentToolGateMiddleware` / `adjudicateTool` 调裁决器 |
| `opencode-server` | `decisionToolSpec()` 起 `AgentToolMcpServer`，写入 opencode 的 `mcp.chua_decision` | `permission.asked` 事件走 `riskAdjudicator()`，拒绝即回 `permission/reply` |
| `claude-code`（类保留，已移出目录） | `--mcp-config` 注入 http MCP 服务，`--allowedTools` 放行 | `--permission-prompt-tool mcp__chua_decision__ai_permission_decision` |
| `codex-cli`（类保留，已移出目录） | `--config mcp_servers.chua_decision.*` 注入 | 无（非交互 `codex exec` 没有审批回调，故不声明 `decision-risk`） |

配置分两层，平台侧存策略、代码侧注入客户端：

- 平台侧：Agent 策略 JSON 的 `decision` 段，字段 `enabled` / `provider_id` / `model` / `risk_assessment` / `decision_tool` / `auto_approve_high_risk` / `minimum_confidence`（默认 `0.8`）。`enabled=true` 必须给 `provider_id`，且 `risk_assessment` 与 `decision_tool` 至少开一个（`AgentExecutionSettings.from` 严格校验，不做静默修正）。
- 代码侧：`agent.decisionsClient(client).decisionConfig(new AgentDecisionConfig(true, true, false, false, 0.8))`；客户端生命周期归调用方，Agent 关闭时不得关闭它。
- 宿主装配顺序：`AgentExecutionConfigurer.configure` → 按 `decision-risk` / `decision-tool` 能力位校验（缺位直接拒绝，不偷偷降级）→ `decisions.client(providerId, model)` → 注入客户端与配置 → `attachRiskAdjudicator` 把 `RuntimeApprovalGate`（基础人工门）与 AI 裁决串联。

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant F as 对话门面
    participant A as Agent 实现
    participant G as 审批门
    participant D as 决策模型
    participant T as 工具

    U->>F: 发送消息
    F->>A: runStream 输入
    A->>A: 模型决定调用工具
    A->>G: adjudicate 工具名与入参
    alt 低风险
        G-->>A: ALLOW
    else 中风险且已启用决策
        G->>D: 是或否裁决
        D-->>G: 概率与置信度
        G-->>A: ALLOW 或 DENY 或 CONFIRM_REQUIRED
    else 高风险或危险级
        G-->>A: CONFIRM_REQUIRED
        A-->>U: CONFIRMATION_REQUEST
        U->>A: resumeStream 回传决策
    end
    A->>T: 执行工具
    T-->>A: 结果
    A-->>U: TOOL_START / TOOL_RESULT / COMPLETE
```

失败语义统一 fail-close：客户端缺失、调用异常、答案不明确或置信度低于 `minimum_confidence` 一律 `CONFIRM_REQUIRED`；CLI 非交互场景无法升级成人机对话，按「拒绝并说明」回 `deny`；危险级操作永远人工确认，不受 `autoApproveHighRisk` 影响。

运行时实现与能力边界（SPI 名 → 实现）：

| SPI 名 | 实现 | 能力边界 |
| --- | --- | --- |
| `opencode-server` | `OpencodeServerAgent`（deeplearning-starter） | 21 位：完整会话、工具与流式，MCP / 技能 / 记忆 / 规划 / plan-task-limit / 工具轮数 / shell 控制 / 决策（risk+tool）/ 重试 / 压缩 / 预算 / 恢复 / runtime-state / 六种编排模式；`PIPELINE` / `FAN_OUT` 由适配层复用 `AgentTaskOrchestrator` 兑现。进程内 `tool(..)` / `skill(..)` / `mcpManager(..)` / `skillManager(..)` 经宿主 JVM 内的 `AgentToolMcpServer`（MCP 服务名 `chua_local_tools`）桥接给子进程，执行仍在宿主进程 |
| `agentscope` | `AgentScopeAgent`（agentscope-starter） | 21 位全能力：MCP、技能、记忆、规划（含量上限，写进 system prompt）、预算、决策、重试、压缩、六种编排模式 |
| `langchain4j` | `LangChain4jAgent`（langchain4j-starter） | 21 位全能力：同 `agentscope`（含 `runtime-state`：宿主注入的状态租约作为记忆与产物落盘目录） |

> **三者能力位逐项相同，行为仍有边界**（2026-12-05 反射 + 源码实读核对）：
> `retryConfig(..)` 的 `maxDelayMillis` 三家均生效；`planMaxTask` 三家均为提示级约束（不硬裁剪模型自产计划）；
> 重试触发口径不同——`opencode-server` 只在「整轮无进展」时重试（已执行工具不重放），另两家按异常重试；
> `toolSafetyPolicy` / `planConfirmation` / `suspendStore` / `executionContext(capture)` 在 `opencode-server` 沿用接口默认实现（跨进程无宿主审批点与 ThreadLocal），调用前需按 `supportedFeatures()` 判断，不要假设四家完全等价。

> `claude-code` / `codex-cli` 已从 SPI 索引移出（类仍保留在 deeplearning-starter，供直接构造或后续恢复）：它们是原生 CLI 叶子，支持 `SINGLE` / `PIPELINE` / `FAN_OUT`、stream、native-session、native-read-only、shell-control、**mcp**、**skills**、**memory**、**planning**、**plan-task-limit**、**tool-iterations**、**budget**、**retry**、**runtime-state**（共 17 位公共位），外加决策能力：`claude-code` 另有 **`decision-tool`** 与 **`decision-risk`**（共 19 位，后者经 `--permission-prompt-tool` 回调真实审批链），`codex-cli` 另有 **`decision-tool`**（共 18 位）。两者都无法兑现 `ROUTER` / `PLAN_AND_EXECUTE`（需要原生子会话与计划审批回调）、`compression`（原生会话历史自管，宿主无法介入压缩）与 HITL `resume`；`codex-cli` 的 `decision-risk` 也不声明——`codex exec` 非交互，没有宿主审批回调通道，改成 `--ask-for-approval` 会破坏现有非交互语义。因此它们不再作为可选运行时。

> 旧 `OpencodeAgent` 仍可二进制加载，但已 `@Deprecated(forRemoval = true)` 且不在 SPI 索引中；新代码用 `opencode-server`。需要全能力时选 `agentscope` / `langchain4j`，不要给 CLI 实现补假能力位。

> **原生 CLI 的 `--allowedTools` 必须以桥实际暴露的工具为准**（2026-12-07）：Claude Code 用 `--permission-mode dontAsk` 时，MCP 桥里的工具即使 `tools/list` 可见，不在 `--allowedTools` 白名单里调用也会被拒。白名单只能取 `AgentToolMcpServer#toolNames()`（桥里同时含 `tool(..)`/`skill(..)` 注册的宿主工具、`McpManager` 与 `SkillManager` 的工具），**不能只遍历 `Agent#tools()`**，否则后两类工具静默失效；也不能无条件放行 `ai_decision`，决策工具未启用时它不在桥上。Codex 侧配置的是整个 MCP 服务端（`mcp_servers.<name>.url`），桥内工具自动可见，不需要逐个放行。探针 `CliAllowedToolsProbe` 直接断言真实 argv。

#### 能力路由（`AgentRouter`）

`AgentRouter` 决定“本轮用哪个已注册实现”，**不创建实例、不改模型、不启动运行时**；默认实现 `CapabilityAgentRouter` 只读调用方投影的候选（`id` / `available` / `features`）。

```java
import com.chua.common.support.ai.agent.AgentRouter;
import com.chua.common.support.ai.agent.CapabilityAgentRouter;
import java.util.List;
import java.util.Set;

AgentRouter router = new CapabilityAgentRouter();
String selected = router.select(
        null,                                  // null = 自动模式；显式名则优先保持
        Set.of("stream", "native-session"),    // 必需能力
        List.of(
                new AgentRouter.Candidate("claude-code", true, Set.of("stream", "native-session")),
                new AgentRouter.Candidate("agentscope", true, Set.of("stream", "memory", "retry"))),
        true);                                 // 显式选择不满足时是否允许换实现
```

- 显式 `preferred` 可用且覆盖全部必需能力 → 保持；显式不满足且 `allowFallback=false` → 返回 `null`，由调用方报错。
- 自动模式或允许回退 → 按候选顺序取第一个 `available` 且覆盖全部必需能力的实现；没有可用候选返回 `null`。
- `id` 大小写不敏感；`features` 构造时做不可变拷贝；候选顺序即自动模式优先级。
- 该契约与 `AgentMode.ROUTER` 无关：后者是主 Agent 对子 Agent 的任务委派，前者是宿主对运行时实现的能力选择。

**能力位的前端展示与数据前提**（2026-12-07 核查，避免把「前端没画」误判成实现遗漏）：

- **已兑现的展示**：Agent 列表显示所选引擎与能力计数/明细（读 `GET /api/agents/runtime/providers`，与配置页同源）；设置页显示引擎能力位并做保存前校验；会话底部状态条显示预算消耗（`turn_end` 的 `budget={limitTokens,usedTokens,remainingTokens,exceeded}`）与重试进度（`retry` 事件的 `retryInfo`）；设置页显示降级提示（`GET /api/agents/engine` 的 `degraded/fallback/reason`）。
- **会话级引擎能力目前无从判定**：`sys_ai_session` 只有 `character_id` / `model_id` / `settings`，没有 agent 或 runtime_provider 绑定；角色侧 `settings.agent.runtime_provider` 是笼统值，`/api/agents/runtime/providers` 返回的是引擎目录。要在会话面板展示「本会话用的是哪个引擎、点亮几位能力」，必须先有「会话 → Agent → 引擎」的后端解析端点，前端无法自行推断。
- **编排拓扑画不出**：`sys_ai_session_trace` 的 `kind` 虽在 DDL 注释里列了 `agent_start` / `agent_end` / `edge`，但后端只写 `turn` / `thinking` / `text` / `tool_*` / `usage` / `hint`，**这三类 agent/edge 事件从未落库**（`buildTraceFlowTree` 正是因此在点事件分支里直接过滤它们）。且 `ChatStreamOrchestrator` 是主聊天链路，`PIPELINE` / `FAN_OUT` 走 `AgentTaskOrchestrator`，不经过该 trace 上报点。要画编排拓扑，得先在后端补写 agent/edge trace，属于新增后端能力。

目标循环与人工确认：

- `goal(SessionGoal)` / `attachGoal(GoalTracker)` / `goalMaxRounds(int)` / `goalPauseTimeout(long)` 绑定目标状态机；`runGoal()` 反复推进直到完成、失败、取消或到达轮次上限。
- `hasGoal()` / `goalStatus()` / `pauseGoal()` / `resumeGoal()` / `cancelGoal(reason)` 查询与切换状态；`GoalStatus` 的 state 为 `PENDING` / `RUNNING` / `PAUSED` / `COMPLETED` / `FAILED` 等。
- 流式执行收到 `CONFIRMATION_REQUEST` 时携带 `replyId` 与 `confirmations`，用户批准/拒绝后调用 `resumeStream(replyId, decisions[, feedback])`；`feedback` 非空时实现应注入修改意见让模型重新规划。
- 收到 `QUESTION_REQUEST` 时携带 `replyId` 与 `questions`，答案经 `answerQuestion(replyId, answers)` 回传。
- `pendingToolRecovery(boolean)` 控制是否允许恢复被暂停的待执行工具；关闭后恢复方法必须直接返回错误事件。

**宿主状态与原生资源**：`AgentRuntimeStateProvider` 由宿主提供会话 ID、工作目录与原生资源租约。`State#acquireResource(key, type, factory)` 返回独占的 `Resource<T>`：默认实现每次新建资源、`close()` 即释放；`Resource#retain()` 用于在挂起审批/问题时请求宿主保留，是否保留、容量与过期由宿主策略决定，默认实现忽略该请求。`key` 必须包含配置身份，禁止放入凭据。

**默认实现边界**：接口里的目标循环、进程内工具、按名禁用工具、人工确认恢复等能力默认抛 `UnsupportedOperationException` 或返回错误事件。调用前应按实现能力判断，不能假设所有 provider 都支持。`AgentStreamEvent.Type` 包含 `REASONING_DELTA`、`THINKING_DELTA`、`TOOL_START`、`TOOL_RESULT`、`COMPLETE`、`TRACE`、`CONFIRMATION_REQUEST`、`QUESTION_REQUEST`、`ERROR`；正文增量在 `delta`，工具输出在 `toolOutput`，执行轨迹在 `trace`。

### 9.3 RAG（`ai.rag`）

```java
import com.chua.common.support.ai.rag.RagClient;
import com.chua.common.support.ai.rag.RagClientSetting;
import com.chua.common.support.ai.rag.RagResponse;

RagClientSetting setting = RagClientSetting.builder().build();

RagClient rag = RagClient.create("memory", setting)
        .topK(10)
        .similarityThreshold(0.5)
        .system("你是一名技术文档助手，只依据给定文档回答");

rag.uploadDocument("guide.pdf", pdfBytes);      // 导入
RagResponse resp = rag.query("如何配置数据源？");
resp.answer();
resp.sources();                                  // 命中文档片段（documentId/content/score）

rag.queryStream("如何配置数据源？", s -> System.out.print(s));
rag.close();
```

| 类型 | 说明 |
| --- | --- |
| `RagClient` | 统一门面：导入、查询、流式查询 |
| `RagPipeline` | 切分 → 向量化 → 存储 → 检索 → 生成 |
| `VectorService` | 向量写入/检索适配 |
| `TextSplitter` / `TextSplitterProvider` | 文本切分（内置 `sentence`） |
| `EmbeddingClient` | 向量化（内置 `memory`） |
| `KnowledgeClient` | 知识库管理 |
| `LocalFileUploadProvider` | 本地文件导入（SPI `local`） |

### 9.4 Agent 编排（Agent / RouterAgent / AgentFlow）

`Agent` 的 SPI 名由部署决定：`opencode-server` / `agentscope` / `langchain4j` 为进程内实现，
`claude-code` / `codex-cli` / `antigravity` 为原生 CLI（二进制缺失时 `available()=false`，
按能力路由自动跳过）。三种编排入口的分工：

| 入口 | 编排者 | 子 Agent 形态 | 适用 |
|---|---|---|---|
| `Agent` + `subAgent(..)` + `mode(..)` | 主 Agent 自身 | 子定义 + `chatClient(id, ..)` | AUTO / ROUTER / PLAN_AND_EXECUTE / PIPELINE / FAN_OUT 由主 Agent 决定 |
| `RouterAgent` | 固定流水线 | 子定义自带 `chatClient` | 只要确定性链式执行 |
| `AgentFlow` | 统一门面 | `ChatClient` 或完整 `Agent` | 主从 / 多 Agent，且需要统一上下文策略 |

`AgentFlow` 的两种上下文策略（默认 `SHARED`）：

- `SHARED`：主 Agent 统筹整体上下文，每次从调用注入「主指令 + 总体目标 + 已完成步骤 +
  本轮角色」；从 Agent 走 chat 模式（每次一次调用，自身无会话）。
- `ISOLATED`：每个 Agent 独立上下文，只注入「角色 + 自己的历史 + 本轮任务」，互相不可见。

```java
import com.chua.common.support.ai.agent.AgentDefinition;
import com.chua.common.support.ai.agent.AgentFlow;
import com.chua.common.support.ai.agent.AgentMode;

AgentFlow flow = AgentFlow.create()
        .master("保持整体目标与已完成步骤一致")       // 统筹指令
        .agent(AgentDefinition.builder().id("planner").instruction("拆解任务")
                .chatClient(plannerClient).build())
        .agent(AgentDefinition.builder().id("coder").instruction("按规划实现")
                .chatClient(coderClient).build())
        .contextMode(AgentFlow.ContextMode.SHARED)   // 或 ISOLATED
        .mode(AgentMode.PIPELINE);                    // 或 FAN_OUT
try (flow) {
    AgentResponse response = flow.run("实现一个 LRU 缓存");
}
```

成员也可以是完整 Agent：`agent(definition, () -> someAgentFactory.get())`（每轮新建，并发安全）
或 `agent(agent)`（固定实例，仅串行），内部经 `AgentBackedChatClient` 转 chat 模式。
已有主 Agent（自带 `subAgent`/`mode`）时用 `master(agent)` 原样委托，且不能再注册流程内成员。
可选 `supervisor(client)` 让主 Agent 在每次成员调用前按整体上下文改写本轮任务
（默认关闭，每次多一次模型请求；改写为空回退原文）。

---

## 10. 数据、WAL 与向量

### 10.1 数据源引擎（`lang.datasource.engine`）

`Engine` 提供 ORM/查询能力，`DdlProvider`、`DslManager`、`EngineInterceptor` 可 SPI 扩展；`lang.datasource.flyway` 提供 `Flyway` / `ScriptConverter` 迁移；`lang.datasource.series` 提供 `SeriesEngine`（`datasource` 实现）。

### 10.2 JOIN 策略（`datasource.join`）

`JoinStrategy`：`none`、`inner`，用于多数据源内存 JOIN。

### 10.3 向量存储（`vector`）

```java
import com.chua.common.support.vector.VectorStorage;
import com.chua.common.support.vector.VectorStorageBuilder;
import com.chua.common.support.vector.Vector;

try (VectorStorage storage = VectorStorageBuilder.newBuilder()
        .type("memory")
        .dimension(768)
        .algorithm("COSINE")
        .build()) {

    storage.add(new Vector("doc-1", new float[]{ /* ... */ }));
    List<Vector> top = storage.search(query, 10);
    storage.remove("doc-1");
}
```

实现：`MemoryVectorStorage`（测试/小规模）、`DefaultVectorStorage`（冷热混合 + B+ 树索引 + mmap 零拷贝）。`VectorMath` 基于 `jdk.incubator.vector` 做 SIMD 距离计算；`RuntimeDetector` 为 SPI（内置 CUDA / cuVS 检测）。

#### 可选后端（SPI）

`type(...)` 的取值就是 `VectorStorageProvider` 的 SPI 名称（大小写不敏感），能否解析取决于 classpath 是否引入了对应 starter；未注册时抛 `IllegalArgumentException`，异常信息会列出当前已注册的类型。除链式构建外，还可用 `VectorStorageProvider.providers()` / `descriptors()` 动态发现，或用 `VectorStorageProvider.createDynamic(name, dimension, algorithm, config)` 按配置键值初始化。builder 未显式设置时 `dimension=128`、`algorithm=euclidean`。

| SPI 名称 | 实现 / 依赖模块 | 关键配置（默认值） | 说明 |
| --- | --- | --- | --- |
| `memory` | `MemoryVectorStorage`（内置） | 无 | 进程内存储，重启即丢，用于测试与临时验证 |
| `jvector` | `JVectorVectorStorage` / `utils-support-jvector-starter` | `mode=ON_DISK`（配置表单默认）；直接 new `JVectorStorageProperties` 时默认 `LARGER_THAN_MEMORY`、`indexPath=./jvector-index`、`graphM=32`、`graphEfConstruction=100`、`searchOverquery=2`、`prepareOnStartup=true` | CPU 图索引；`ON_DISK` 落盘，`LARGER_THAN_MEMORY` 走 PQ 压缩 |
| `zvec` | `ZvecVectorStorage` / `utils-support-zvec-starter` | `path=./zvec-index`、`hnswM=16`、`efConstruction=200`、`queryEf=64`、`enableMmap=false`、`flushOnWrite=false` | 基于 `org.zvec:zvec-java:0.8.0` 的嵌入式向量库；一个目录一个集合；默认不逐条 flush，`close()`/`rebuild()` 时落盘；维度不一致直接报错 |
| `milvus` | `MilvusVectorStorage` / `utils-support-milvus-starter` | `host=127.0.0.1`、`port=19530`、`collection=vector_store`、`token`（无默认，Zilliz Cloud 必填） | 远程服务，需先部署 Milvus |

数据库形态的 `mysql` / `postgresql` 也实现了该 SPI，但需要宿主注入 `DataSource`（`descriptor().requiresDataSource()` 为 `true`）；`vector` 为按硬件自动选择 cuVS / JVector 的聚合实现，见 `utils-support-vector-starter`。

Zvec 用法（集合目录由业务按知识库分配，需先引入 `utils-support-zvec-starter`）：

```java
import com.chua.common.support.vector.Vector;
import com.chua.common.support.vector.VectorStorage;
import com.chua.common.support.vector.VectorStorageBuilder;
import com.chua.zvec.support.configuration.ZvecStorageProperties;

ZvecStorageProperties props = new ZvecStorageProperties();
props.setPath("/data/vector/kb-1");   // 一个目录对应一个集合；空目录按当前维度新建

try (VectorStorage storage = VectorStorageBuilder.newBuilder()
        .type("zvec")
        .dimension(768)
        .algorithm("COSINE")
        .properties(props)
        .build()) {

    storage.add(new Vector("doc-1", new float[]{ /* ... */ }));
    List<Vector> top = storage.search(query, 10);
}
```

也可按配置键值直接创建（键名与 `descriptor()` 声明一致）：

```java
import com.chua.common.support.vector.VectorCompareAlgorithm;
import com.chua.common.support.vector.VectorStorage;
import com.chua.common.support.vector.VectorStorageProvider;

import java.util.Map;

Map<String, Object> config = Map.of("path", "/data/vector/kb-1", "hnswM", "16");
try (VectorStorage storage = VectorStorageProvider.createDynamic(
        "zvec", 768, VectorCompareAlgorithm.cosine(), config)) {
    // ...
}
```

### 10.4 树（`tree`）

`BTree` / `BPlusTree` 统一由 `TreeEngine` 抽象，`BinaryTreeConverter` 支持 B/B+ 树与二叉树互转，`TreeNode` 为转换节点。

`FileTreeEngine<K,V>` 是 `TreeEngine` 的文件型实现：使用按键范围划分的分片，每个分片使用磁盘 B+ 树页；点查只读取目录定位的分片及索引路径，范围查询只读取与范围相交的页。达到分片容量后，在下一次插入新键前拆分该分片；拆分和显式 `compact()` 会扫描各自的一个分片，普通操作不会扫描整个数据目录。页追加写入、CRC 校验并由原子清单切换根页；过期页通过 `compact()` 回收。目录采用独占文件锁，同一时间只允许一个打开实例。

键和值须提供稳定版本号的 `Codec`，避免对磁盘文件执行 Java 原生对象反序列化。内置 `stringCodec()`、`integerCodec()`、`longCodec()` 可直接使用；自定义编码器的 `id()` 需在重开时保持一致。页大小固定为 64 KiB，页或条目超出容量会明确抛错，不会截断。

```java
import com.chua.common.support.tree.FileTreeEngine;
import java.nio.file.Path;

try (var tree = FileTreeEngine.open(Path.of("data/users-tree"), 64, 1024,
        FileTreeEngine.stringCodec(), FileTreeEngine.stringCodec())) {
    tree.put("user-001", "张三");
    var user = tree.get("user-001");
    var users = tree.range("user-000", "user-100");
    var binaryTree = tree.toBinaryTree();
    tree.compact(); // 显式回收更新和删除产生的未引用页
}
```

`toBinaryTree()` 与 `restore(TreeNode)` 遵循既有右斜有序链契约；这两个显式转换会遍历全部条目，`restore` 会将每条记录实际提交到磁盘清单。需要随机访问的大数据不要将二叉树转换作为常规查询路径。

---

## 11. 导出、文档与图像

### 11.1 导出（`export`）

两个入口，均在 `Documents`：

```java
import com.chua.common.support.export.Documents;
import com.chua.common.support.export.ExportResult;

// 接口一：List → 文档
ExportResult r1 = Documents.of(rows)
        .format("xlsx")
        .output(new File("out.xlsx"))
        .export();

// 接口二：模板替换
ExportResult r2 = Documents.ofTemplate(new File("template.docx"))
        .put("name", "张三")
        .put("items", items)
        .output(new File("out.docx"))
        .export();
```

SPI：`DocumentGenerator`（数据直出）、`TemplateFiller`（模板填充）、`MetaResolver`（列元数据：`javabean` / `third-party` / `export`）、`ValueConverter`。`Engines` 负责把「格式 + 引擎别名」解析成实现；输出目标由 `Outputs` 统一处理。

### 11.2 文档生成（`document`、`lang.document`）

`DocumentProvider`（`html` / `markdown` / `benchmark-html`）、`OpenApiDocumentProvider`（`html`）、`DocumentParser`、`DocumentTemplate`、`HtmlRenderer`、`MarkdownRenderer`。

### 11.3 图像（`image`、`codec.image`）

```java
import com.chua.common.support.image.ImageProcessors;

byte[] out = ImageProcessors.from(bytes)
        .resize(800, 600)
        .grayscale()
        .rotate(90)
        .toBytes("png");
```

`ImageProcessor` SPI：`jdk`、`rust`（由 rust 模块提供）；`ImagePipeline` 负责管线；`QrCode` 为二维码/条形码编解码接口。

### 11.4 视频编解码（`codec.video`）

`VideoEncoder` / `VideoDecoder` / `VideoFrame` / `VideoPacket` / `PixelFormat`，为 ffmpeg 等外部实现提供中性帧表示。

---

## 12. 平台与运维

| 包 | 能力 |
| --- | --- |
| `host` | 主机指纹：`HostAnchor` 锚点、`HostFacts` 快照、`HostIdentity.generate/verify/match`，支持 75% 相似度与最少匹配数 |
| `apm` | `OtnlEngine` SPI + SkyWalking 对齐模型（Service/Instance/Endpoint/Trace/Span/Topology/Alarm/Profile/Log/Metric）与 ORM 通道 |
| `service` | `ServiceBuilder`：本地/远程（SSH）启停、安装、卸载、状态；`PidFileProcessTracker` |
| `browser` | `BrowserEngine` SPI（`cdp` 实现）、`BrowserPage`、截图 |
| `modules` | `ModuleLoader`（JPMS 模块导出） |
| `env` | CUDA 环境下载与安装（`CudaEnvLoader` / `CudaEnvironmentInstaller`） |
| `setting` | `@GlobalSettingGroup` 全局设置分组 |
| `osgi` | 宿主与插件共享的 OSGi 契约（`BundleApplication` / `BundleContext` / `OsgiLauncher` / `OsgiServiceDescriptor`），只依赖 JDK；2026-12-02 起随 common-starter 一起发布，不再单独成模块 |

```java
import com.chua.common.support.service.ServiceBuilder;

ServiceBuilder.local()
        .withJar("./app.jar")
        .withServiceName("demo")
        .withPidFile("./demo.pid")
        .toLocation()
        .start();

ServiceBuilder.remote()
        .withJar("./app.jar")
        .withServiceName("demo")
        .toRemoteKey("10.0.0.8", 22, "root", "/root/.ssh/id_rsa")
        .connect()
        .start();
```

---

## 13. 其它子系统

| 包 | 说明 |
| --- | --- |
| `shmqueue` | 共享内存队列：`ShmQueue.create(name, capacity, slotSize, mode)` / `attach(name)`，`send` / `recv` / `recvTimeout`，带错误码常量 |
| `probability` | `ProbabilityCollision`（SPI `simple`），用于布隆/计数碰撞 |
| `value` | `Value` / `LazyValue` / `ExpireValue` / `NumberValue` |
| `tree` | B/B+ 树（见 10.4） |
| `matcher` | `MatcherUtils.matchPath` / `matchStart` / `extractTemplateVariables` / `getMatchingPattern` |
| `mock` | `MockEnvironment`、`MockString` |
| `math` | `math.unit.size.SizeValue.parse("12MB")`、`SizeUnit` |
| `language` | 拼音（`Pinyin`、`PinyinFactory`、`PinyinConverter`）、分词（`Tokenizer`、`Word`） |
| `sync` | 旧版同步模型（Input/Output/Sink/SyncFlow） |
| `proxy` | `ProxyFactory`、`ProxyUtils`、方法拦截（`Around`、`DelegateMethodIntercept`、`VoidMethodIntercept`、`BridgingMethodIntercept`） |
| `serialize` | `Serializer` / `SerializerProvider` / 反序列化策略 |
| `function` | `SafeOptional`、`SafeConsumer` / `SafeFunction` / `SafeSupplier` / `SafePredicate`、`NamedThreadFactory` |
| `base` | `Options`（字符串选项）、`Serialization`、`StringToConfigConverter`、校验分组 |
| `config` | 配置中心、加载器、`ConfigParser`（json / jsonl / properties / properties-xml / xml / ini / dotenv）、配置源 |
| `expression` | `ExpressionResolver`（`default`） |
| `document` | 文档生成请求/结果 |
| `enums` | `Action` 业务动作 |
| `stream` | `StreamCompressor` |
| `reflection` | `ReflectUtils`、`FieldStation` |
| `pool` | `PooledObjectClient` |
| `content` | `ObjectContent`（Map 底座） |

### 13.1 终端视图与表格渲染（`lang.view`）

```java
import com.chua.common.support.lang.view.ViewFormatter;

String box   = ViewFormatter.drawBoxedTable(ViewFormatter.extractRows(rows), 1);
String plain = ViewFormatter.drawBorderlessTable(ViewFormatter.extractRows(rows), 1);
String md    = ViewFormatter.drawMarkdownTable(ViewFormatter.extractRows(rows), 1);
```

`extractRows` 自动识别四种数据形态：

| 入参 | 渲染结果 |
| --- | --- |
| `Map` | 两列 `Key` / `Value` |
| `List<Map>` | 所有 key 的并集作为表头 |
| `List<POJO>` | 反射字段作为列（含父类） |
| `List<简单类型>` | 单列 `#` |

`ViewParser` SPI 提供更高层封装：`list`、`table`、`kv`、`card`、`tree`、`md`、`plain`、`json`、`barchart`。

### 13.2 模板抽取（`lang.template`、`lang.json`）

用「带占位符的模板」从另一份文本中反向取值：

```java
import com.chua.common.support.lang.json.JsonTemplateExtractor;
import com.chua.common.support.lang.template.TemplateExtractor;

TemplateExtractor extractor = new JsonTemplateExtractor();

Map<String, Object> vars = extractor.extract(
        "{\"id\":\"{id}\",\"name\":\"{name}\"}",     // 模板
        "{\"name\":\"张三\",\"id\":123}");            // 输入（顺序可不同）

boolean full = extractor.matches(template, input);
var result = extractor.extractResult(template, input);  // 含 missing()
var ordered = extractor.extractVars(template, input);   // 带路径，按模板顺序
```

`{变量名}` 支持整值占位与内嵌（`前缀{变量}后缀`），值保留原始类型。

### 13.3 表达式与脚本（`lang.ast`、`task.script`）

```java
import com.chua.common.support.lang.ast.ExpressionParser;
import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.spi.ServiceProvider;

ExpressionParser sql = ServiceProvider.of(ExpressionParser.class).getExtension("sql");
BTreeNode tree = sql.parse("age > 18 AND status = 'active'");
String back = sql.generate(tree);
```

| 能力 | 入口 |
| --- | --- |
| 表达式 AST | `ExpressionParser`：`sql`、`cypher`、`lucene`、`expr`（正反向解析） |
| 表达式求值 | `expression.ExpressionResolver`（SPI `default`） |
| 脚本执行 | `task.script.ScriptFlow.of("java")` / `of("python")`，`execute(Path, context)` / `executeBatch(Path, context)` |
| 脚本提供者 | `ScriptProvider`：`java`、`python`、`groovy`、`shell`、`node`、`powershell`、`php`、`kotlin`；`ScriptFlow.engines()` 查询可用引擎 |
| CLI 工具 | `lang.cmd.CliTool`：`tshark`、`aria2c`、`nvidia-smi`；`Cmd` / `Commands` 注册自定义命令 |

### 13.4 二维码与条码

`image.QrCode` 是编解码接口（`encode` / `decode`，支持 `QR_CODE`、`BARCODE`）；`lang.qr` 提供样式配置（前景/背景、码眼、圆点、Logo、容错级别）。

具体生成实现在 `utils-support-zxing-starter`：

```java
import com.chua.common.support.lang.qr.QrSetting;
import com.chua.zxing.support.qr.DefaultQrCode;

DefaultQrCode qr = new DefaultQrCode(new QrSetting());
qr.out("https://example.com", outputStream);
```

### 13.5 树、值包装、代理、共享内存、概率

```java
// B+ 树
import com.chua.common.support.tree.BPlusTree;
BPlusTree<String, String> tree = new BPlusTree<>(64);
tree.put("k", "v");
tree.get("k");                 // Optional<String>
tree.range("a", "z");
tree.toBinaryTree();

// 值包装
import com.chua.common.support.value.LazyValue;
import com.chua.common.support.value.Value;
Value<String> lazy = LazyValue.of(() -> load());
lazy.getValue();

// 动态代理
import com.chua.common.support.proxy.ProxyUtils;
MyService proxy = ProxyUtils.proxy(MyService.class, MyService.class.getClassLoader(), handler);

// 共享内存队列（SPIN / BLOCK / HYBRID）
import com.chua.common.support.shmqueue.ShmQueue;
try (ShmQueue q = ShmQueue.create("/demo", 1024, 256, ShmQueue.Mode.HYBRID)) {
    q.send(1, bytes);
    ShmQueue.Message msg = q.recvTimeout(1_000_000_000L);
}

// 概率碰撞
import com.chua.common.support.probability.ProbabilityCollision;
ProbabilityCollision pc = ServiceProvider.of(ProbabilityCollision.class).getExtension("simple");
pc.hit(0.1);
pc.hitPercent(5);
```

### 13.6 SQL 格式化与高亮（`lang.format`）

```java
import com.chua.common.support.lang.format.Formatter;
import com.chua.common.support.lang.format.HighlightConfig;
import com.chua.common.support.lang.format.SqlFormatterFactory;
import com.chua.common.support.lang.format.SqlHighlighter;

Formatter formatter = SqlFormatterFactory.getFormatter(sql);   // 自动识别 DDL/DML
String pretty = formatter.format(sql);

String highlighted = SqlHighlighter.highlight(sql, new HighlightConfig());
```

### 13.7 主机指纹（`host`）

```java
import com.chua.common.support.host.HostIdentity;
import com.chua.common.support.utils.SystemUtils;

String id = SystemUtils.uniqueId();                 // 由不可变锚点生成
boolean same = SystemUtils.verifyUniqueId(id);       // 同机校验
HostIdentity.Match m = SystemUtils.verifyId(id);     // 相似度明细（matched/ratio/mismatchedFields）
```

锚点由 `HostAnchor` 声明（主板/CPU/磁盘/网卡等），`HostFacts` 是一次采集的快照；`HostIdentity` 支持 75% 相似度 + 最少 2 项匹配的容错判定。

### 13.8 统一返回、分页与版本（`lang.code`、`lang.version`）

```java
import com.chua.common.support.lang.code.ReturnResult;
import com.chua.common.support.lang.code.PageResult;
import com.chua.common.support.lang.version.Version;

ReturnResult<User> ok = ReturnResult.ok(user);
ReturnResult<Void> err = ReturnResult.error("500", "服务器错误");

ok.isSuccess();
ok.map(User::getName);                 // 映射不影响成败
ok.ifOk(u -> log.info("{}", u)).ifError(msg -> log.warn(msg));
ok.orElseGet(() -> fallback).getData();

PageResult<User> page = PageResult.<User>builder()
        .pageNo(1)
        .pageSize(20)
        .total(100)
        .totalPages(5)
        .data(list)
        .build();

Version v = Version.of("2.0.0-beta");
v.isHigherThan("1.9.9");
v.isAtLeast("2.0.0");
v.getMajor();                                   // 2
Version.parseFromMaven("spring-core-5.3.21.jar"); // 5.3.21
```

> `ReturnResult` 的 `code` 是 `String`（不是 int），便于和业务错误码体系对齐。

### 13.9 进度条（`lang.process`）

```java
import com.chua.common.support.lang.process.ProgressBar;

try (ProgressBar pb = new ProgressBar("下载", 100)) {
    for (int i = 0; i <= 100; i++) {
        pb.stepTo(i);
    }
    pb.setExtraMessage("校验中");
}

// 直接包装集合/流，自动按元素推进
ProgressBar.wrap(list, "处理").forEach(this::handle);
ProgressBar.wrap(inputStream, "读取");
```

内置样式：`COLORFUL_UNICODE_BLOCK`、`UNICODE_BLOCK`、`ASCII`、`PYTHON_DOWNLOAD`、`PYTHON_LOADING`、`RAINBOW`、`MATRIX`、`FIRE`、`OCEAN`、`NEON`、`SUNSET` 等；`ProgressBar.builder()` 可定制。

### 13.10 日期与占位符（`lang.date`、`lang.placeholder`）

```java
import com.chua.common.support.lang.date.DateTime;

DateTime.now();
DateTime.parse("2024-01-01 12:00:00");
DateTime.format(DateTime.now(), "yyyy-MM-dd");
DateTime.betweenDays(start, end);
DateTime.isToday(DateTime.now());
```

```java
import com.chua.common.support.lang.placeholder.*;
import java.util.Map;

PropertyResolver resolver = CompositePropertyResolver.createDefault(
        new MapMixSystemPlaceholderResolver(Map.of("app.name", "demo")));

String text = resolver.resolvePlaceholders("${app.name} 启动于 ${app.port:8080}");
```

支持 `${key}`、`${key:默认值}`、函数调用、三目与数组下标；解析源可叠加 Map、Properties、系统属性、环境变量。

### 13.11 命令执行与会话（`lang.cmd`）

```java
import com.chua.common.support.lang.cmd.*;
import java.util.concurrent.TimeUnit;

// ① 一次性执行：超时/非零退出都体现在 CmdResult
CmdResult result = CmdExecutors.execute("mvn -v", 30, TimeUnit.SECONDS);
System.out.println(result.getExitCode() + " / " + result.getStdout());

// ② 命令行字符串 → 平台参数数组（Windows: cmd /c；Unix: /bin/sh -c），供自定义执行器复用
String[] argv = CmdExecutors.parseCommand("python -c \"print('hi')\"");

// ③ 长命令会话：先拿句柄，再实时收输出 / 等待 / 关闭
try (CmdSession session = CmdExecutors.getExecutor().open(
        "ping 127.0.0.1",
        CmdOptions.timeout(5, TimeUnit.SECONDS))) {
    session.onOutput(line -> System.out.println(line.text()));   // record: seq / stderr / text
    CmdResult done = session.completion().get(6, TimeUnit.SECONDS);
    System.out.println(session.state() + " / " + session.exitCode());
}
```

- `CmdExecutor` 是 SPI（默认 `ProcessCmdExecutor`，名称 `process`）；`CmdExecutors.getExecutor()` 取当前实现，`setDefaultName` / `refresh` 可切换。
- `CmdSession` 把“启动”和“等待”拆开：`completion()` 只等直接子进程退出，不等输出管道排空；`close()` 返回后 `isAlive()=false`；超时由实现主动关闭并置 `TIMED_OUT`。
- 整树终止能力看 `CmdExecutor#supportsTreeTermination()`；不具备时 `treeAlive()` 只是尽力而为的快照，不能当“树已清空”的证明。
- 输出以 `onOutput` 实时推送为主，`stdout()` / `stderr()` 是有界回放（保留头尾、中间只计数）；是否截断看 `CmdOutput.truncated()`。
- 会话不会自行消失：终态会话由 `CmdSessions` 保留一段时间供回放，直到空闲 TTL 到期或被显式移除。

---

## 14. SPI 扩展点总表

下表来自 `src/main/resources/META-INF/extensions/`，key 为调用 `getExtension(key)` 时使用的名字。

| 接口 | key → 实现 |
| --- | --- |
| `file.FileSystem` | `csv`、`json`、`xml`、`txt`、`zip`、`archive`、`tar` |
| `network.client.spi.HttpClientExecutor` | `okhttp`、`httpclient5`；`jdk` 内置（不写扩展文件）；`httpclient` 为预留名 |
| `network.server.Server` | `jdk` / `jdk-http`、`nio` / `nio-http`、`aio` / `aio-http` / `iocp`、`jdk-tcp` / `tcp`、`aio-tcp` / `tcp-aio`、`jdk-udp`、`jdk-telnet`、`jdk-websocket`、`ftp`、`ftps`、`sip`、`sniff-tcp`、`http-proxy`、`jdk-http-proxy`、`socks5-proxy`、`tcp-proxy`、`aio-http-proxy`、`aio-tcp-proxy` |
| `network.server.SyncServer` | `http`、`websocket`、`tcp`、`udp` |
| `network.sync.SyncClient` | `http`、`websocket`、`tcp`、`udp` |
| `network.server.filter.ServerFilter` | `ip`、`firewall`、`rate-limit`、`routing`、`request-id`、`request-timeout`、`ipc`、`response-rewrite`、`gzip`、`cors`、`ws-proxy`、`url-mapping`、`shell-url-mapping`、`invoker_inject`、`ai_token` |
| `network.server.filter.rate.RateLimitProvider` | `guava` |
| `network.server.parser.ServerHandlerAnnotationParser` | `request-method`、`ipc-method` |
| `network.server.resolver.HandlerMethodArgumentResolver` | `default` |
| `network.annotations.ListenerParser` | `javax`、`custom`、`objectcontext` |
| `network.discovery.ServiceDiscovery` | `peerMesh`、`registry-hub`、`registry-client` |
| `network.dns.DnsResolverProvider` | `jndi` |
| `network.dns.DnsServerProvider` | `simple`（`SimpleDnsServer`） |
| `network.download.DownloadService` | `default`、`aria2` |
| `network.download.extractor.Extractor` | `zip`、`tar`、`tar.gz`、`tgz`、`gz` |
| `network.ip.pool.IpCollector` | `none`（默认空采集器，`@SpiDefault`）；真实采集器由各 starter 独立注册，不得抢占默认名 |
| `network.rpc.RpcClient` / `RpcServer` | `native` |
| `scatter.ScatterRemoteClient` | `tcp`、`udp` |
| `ai.chat.ChatClient` | `memory`（+ 各 cloud starter） |
| `ai.embedding.EmbeddingClient` | `memory` |
| `ai.rag.RagClient` | `memory` |
| `ai.rag.RagClient$UploadProvider` | `local` |
| `ai.splitter.TextSplitterProvider` | `sentence` |
| `ai.rule.RuleBuilder` | `native` |
| `ai.image.AiImageDetector` | `heuristic`（默认；模型实现由各引擎 starter 注册，不得抢默认） |
| `ai.chat.ToolOutputImageHandler` | `text`（默认，`@SpiDefault`）、`follow-up-user`、`inline`；`-Dplugin.ai.tool-output-image.handler=<name>` 切换 |
| `browser.BrowserEngine` | `cdp` |
| `codec.Decoder` | `keylog` |
| `config.parser.ConfigParser` | `properties`、`properties-xml`、`xml`、`json` / `json5`、`jsonl`、`ini` / `cfg`、`dotenv` / `env`（同包注解注册，无扩展文件） |
| `collection.wrap.CollectionBackend` | JDK / Eclipse Collections |
| `concurrent.lock.LockProvider` | `semaphore`、`circular` |
| `concurrent.offset.OffsetStore` | 文件实现 |
| `concurrent.rate.RateLimiter`（provider） | `guava` |
| `datasource.join.JoinStrategy` | `none`、`inner` |
| `document.DocumentProvider` | `html`、`markdown`、`benchmark-html` |
| `export.spi.MetaResolver` | `javabean`、`third-party`、`export` |
| `image.ImageProcessor` | `jdk`、`rust` |
| `lang.algorithm.cipher.AesSymmetricCipher` | `jdk` / `default`（AES/CBC/PKCS5Padding，密文前置 16 字节随机 IV） |
| `lang.algorithm.cipher.DesSymmetricCipher` | `jdk` / `default`（已废弃，新项目用 AES 或 SM4） |
| `lang.algorithm.cipher.RsaAsymmetricCipher` | `jdk` / `default`（`JdkRsaCipher`，2048/4096 位）；`bc`（`BcRsaAsymmetricCipher`，jdk15on 模块） |
| `lang.algorithm.cipher.Ed25519SignatureCipher` | `jdk` / `default`（`JdkEd25519SignatureCipher`，仅签名验签） |
| `lang.algorithm.cipher.PublicKeyDeriver` / `PrivateKeyDeriver` | `ed25519`（种子派生与私钥派公钥）、`rsa`（私钥派公钥） |
| `lang.algorithm.cipher.PublicKeyExporter` / `PrivateKeyExporter` / `PublicKeyImporter` / `PrivateKeyImporter` / `PemPublicKeyConverter` / `PemPrivateKeyConverter` | `ed25519`、`rsa`（DER 导入导出与 PEM 互转） |
| `lang.algorithm.crypto.Codec` | `aes` / `aes-cbc`、`aes-gcm`、`sm4`、`des`、`hex`、`keylog` / `hpke` |
| `lang.algorithm.crypto.StreamCodec` | `aes-gcm` / `aes`、`keylog` / `hpke` |
| `lang.benchmark.Benchmark` | `k6`、`java` |
| `lang.cmd.CliTool` | `tshark`、`aria2c`、`nvidia-smi` |
| `lang.datasource.flyway.Flyway` | `flyway` |
| `lang.datasource.flyway.ScriptConverter` | `default` |
| `lang.datasource.series.SeriesEngine` | `datasource` |
| `lang.directory.PolledDirectory` | `filesystem` |
| `lang.document.OpenApiDocumentProvider` | `html` |
| `lang.view.ViewParser` | `list`、`table`、`kv`、`card`、`tree`、`md`、`plain`、`json`、`barchart` |
| `mock.MockString` | 源码登记 `CreditCardMockString`（`creditcard` / `credit-card`、`credit-card-no`）与 `UserProfileMockString`（`user-profile` / `userinfo` / `user-info` / `profile`）；更多生成器由 `@AutoSpi` 生成索引 |
| `objects.creator.Quick` | `quick` |
| `objects.environment.ConfigValueExpressionResolver` | `default` |
| `objects.inject.BeanDefinitionConfigInjector` | `default` |
| `objects.inject.BeanDefinitionMethodInjector` | `default`、`jsr` |
| `objects.inject.BeanDefinitionServiceInjector` | `default` |
| `objects.register.BeanDefinitionRegister` | `default`、`annotation`、`spi` |
| `objects.resolver.BeanConstructorResolver` | `default` |
| `probability.ProbabilityCollision` | `simple` |
| `serialize.DeserializationPolicy` | `denylist` |
| `storage.FileStorage` | 各对象存储 starter 注册 |
| `task.backup.BackupProvider` | `database`（daily / directory / polled 由 `BackupManager` 回退内置实现） |
| `task.backup.DatabaseBackupProvider` | `mysql`、`postgresql`、`sqlserver`、`h2`、`sqlite`、`jdbc`（原生工具缺失/失败时调度器回落 `jdbc`） |
| `task.backup.TableBackupProvider` | `mysql`、`postgresql`、`sqlserver`、`h2`、`sqlite`、`jdbc`（表级备份，清单为空即失败） |
| `vector.VectorStorageProvider` | `memory` |
| `vector.RuntimeDetector` | `wal-store-detector` |
| `wal.WalFileSystem` | `wal-kv`、`wal-ts`、`wal-vec`、`wal-filesearch` |

> 另有 `META-INF/services/` 下的标准 `ServiceLoader` 登记：`Serialization`、`CollectionBackend`、`ImageProcessor`、`ServiceDiscovery`、`Server`、`ProbabilityCollision`、`ServiceManager`、`ServiceProcessTracker`、`ScriptProvider`。

---

## 15. 配置项与系统属性

| 项 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `chua.host.id.salt` | 系统属性 | 空 | 主机指纹盐值（`HostIdentity.SALT_PROPERTY`） |
| `ServerSetting.workerThreads` | int | CPU×2 | 服务端工作线程 |
| `ServerSetting.bossThreads` | int | CPU | Boss 线程 |
| `ServerSetting.maxConnections` | int | 1000 | 最大连接数 |
| `ServerSetting.backlog` | int | 128 | 连接队列 |
| `ServerSetting.tcpNoDelay` | boolean | true | 禁用 Nagle |
| `ServerSetting.idleTimeout` | int | 5000 | 空闲超时（ms） |
| `WalConfig.syncOnWrite` | boolean | true | 每次写入 fsync |
| `WalConfig.fsyncBatchSize` | int | 100 | 批量 fsync 条数 |
| `WalConfig.fsyncBatchIntervalMs` | long | 50 | 批量 fsync 间隔 |
| `WalConfig.maxSegmentBytes` | long | 64MB | 分片大小 |
| `WalConfig.keepCheckpointedSegments` | int | 1 | 保留 checkpoint 分片数 |
| `HttpClientBuilder.connectTimeout` / `readTimeout` | long | 实现默认 | 连接/读取超时（ms） |

---

## 16. 扩展开发

新增一个扩展只需三步（以新增文件系统为例）：

1. 实现接口（可加 `@Extension` / `@SpiOrder`）。
2. 建 `src/main/resources/META-INF/extensions/com.chua.common.support.file.FileSystem`。
3. 写一行 `mytype=com.example.MyFileSystem`。

```text
src/main/resources/META-INF/extensions/com.chua.common.support.file.FileSystem
mytype=com.example.MyFileSystem
```

调用方无需改代码：

```java
FileSystem fs = FileSystem.create("mytype");
```

**条件加载**：实现类上加 `@ConditionalOnClass`（依赖类存在才加载）、`@ConditionalOnProperty`（配置开关）、`@ConditionalOnMissingClass`，避免可选依赖缺失时启动失败。

**优先级**：`@SpiOrder(n)` 或 `@Spi(order = n)`，数值越大越优先；`getExtensionFactory(name)` 会按此顺序做故障降级。

---

## 17. 构建与依赖

### 17.1 编译要求

- JDK 25（`<release>25</release>`）。
- 编译器显式开启 `--enable-preview`、`--add-modules=jdk.incubator.vector`，并为 `jdk.compiler` 打开 `--add-exports/--add-opens`（注解处理与 AST 能力需要）。
- 源码 UTF-8、无 BOM；Lombok 作为注解处理器参与编译。

```bash
mvn -pl utils-support-core-parent/utils-support-common-starter -am clean package
```

### 17.2 运行期依赖

| 依赖 | 用途 | 是否可排除 |
| --- | --- | --- |
| `slf4j-api` | 日志 | 否 |
| `guava` | 集合/缓存/限流 | 否 |
| `jackson-databind` + `jackson-datatype-jsr310` | JSON / 时间类型 | 否（可换 `gson` / `fastjson` starter） |
| `reactor-core` | HTTP 异步返回 `Mono` | 否 |
| `eclipse-collections` | `collection.wrap` 默认后端 | 可排除，自动回退 JDK |
| `lombok` | 编译期 | `provided` |

---

## 18. 边界：这些能力不在本模块

旧版 README 中曾出现、但当前代码已**移除或迁出**的能力，请勿在本模块中查找：

| 能力 | 现状 |
| --- | --- |
| 加密编解码 `CodecBuilder` / `CryptoType` | 迁至 `utils-support-crypto-starter` |
| 死信队列 `DeadLetterQueue` | 已移除 |
| 缓存下载器 `CachedDownloader` | 已移除；下载用 `network.download.DownloadService` |
| `TextChat` / `ImageChat` 门面 | 已移除；统一用 `ai.chat.ChatClient` 的 `generateImage` / `generateVideo` |
| `Orchestrator` 任务编排 | 已移除；用 `utils-support-flow-starter` 的 `Flow` |
| ACME 证书 | 迁至 `utils-support-acme-starter` |
| 进度条 | 在 `lang.process.ProgressBar`（不是 `printer` 包） |
| 7z / zip4j / yaml / excel / pdf / word 文件系统 | 在 `utils-support-filesystem-starter` |
| 数据库驱动与连接池 | 在 `utils-support-datasource-parent` 各模块 |
| AI 厂商协议 | 在 `utils-support-cloud-parent` 各模块（`openai`、`claude`、`zhipu` 等） |

---

## 19. 文档索引

| 文档 | 路径 |
| --- | --- |
| 父模块说明 | [../README.md](../README.md) |
| utils 仓库总览 | [../../README.md](../../README.md) |
| 文件系统实现 | [../utils-support-filesystem-starter/README.md](../utils-support-filesystem-starter/README.md) |
| 网络实现 | [../utils-support-network-starter/README.md](../utils-support-network-starter/README.md) |
| 流程执行 | [../../utils-support-datatask-parent/utils-support-flow-starter/README.md](../../utils-support-datatask-parent/utils-support-flow-starter/README.md) |
| 数据同步 | [../../utils-support-datatask-parent/utils-support-datasync-starter/README.md](../../utils-support-datatask-parent/utils-support-datasync-starter/README.md) |
| 任务分发说明 | [src/main/java/com/chua/common/support/taskdistribution/README.md](src/main/java/com/chua/common/support/taskdistribution/README.md) |

---

## 许可证

Apache License 2.0
