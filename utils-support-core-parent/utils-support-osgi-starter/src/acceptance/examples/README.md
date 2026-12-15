# OSGi 无缝接入示例（纯 `@Spi` 注解，bundle 不写框架代码）

目标口径：**OSGi bundle 只写一个 `@Spi` 注解即被 `ServiceProvider` 识别**——
不需要 Activator、不需要调用框架注册 API、不需要写
`META-INF/extensions` 索引、不需要宿主按 bundle 做任何映射。
宿主启动框架、安装并启动 bundle 即可；停止/卸载自动反注册。

## 结构

| 目录 | 是什么 | 部署位置 |
| --- | --- | --- |
| `host/example/osgi/greeter/Greeter.java` | 共享接口（契约） | 宿主 classpath，且经 `org.osgi.framework.system.packages.extra` 与注解包一并导出为系统包 |
| `bundle-a/example/osgi/greeter/a/HelloGreeter.java` | 实现（`@Spi("hello")`） | 打进 bundle jar |

## bundle 侧（只有两样东西）

实现类只有一个注解：

```java
package example.osgi.greeter.a;

import com.chua.common.support.spi.annotations.Spi;
import example.osgi.greeter.Greeter;

@Spi("hello")
public class HelloGreeter implements Greeter {
    @Override
    public String greet(String name) {
        return "Hello, " + name + "!";
    }
}
```

`META-INF/MANIFEST.MF`（`bundle-a/` 下已备好）：

```
Bundle-SymbolicName: example.osgi.greeter.a
Bundle-Version: 1.0.0
Import-Package: example.osgi.greeter,com.chua.common.support.spi.annotations
DynamicImport-Package: *
```

要点：

- **不要把接口类打进 bundle jar**，接口只从宿主导入（系统包或 `Import-Package`），
  否则类身份分裂、`ServiceProvider.of(接口)` 查不到实现。
- `Import-Package` 只列**宿主提供**的包（共享接口 + `@Spi` 注解所属包），
  不要写 `*;resolution:=optional`，那会屏蔽 bundle 私有类。
- 没有 `Bundle-Activator`、没有任何框架代码——启动后宿主自动扫描发布。

## 宿主侧（只管启框架 + 装 bundle）

```java
import com.chua.common.support.spi.ServiceProvider;
import com.chua.osgi.support.FelixOsgiLauncher;
import example.osgi.greeter.Greeter;

FelixOsgiLauncher launcher = new FelixOsgiLauncher();   // id 缺省 default
launcher.start(Map.of(
        "org.osgi.framework.storage", "./osgi-cache",
        // 接口与 @Spi 注解包导出为系统包：bundle 用 Import-Package 导入即同一 Class
        // （注解包不导出时 bundle 解析会缺 osgi.wiring.package 直接卡在 INSTALLED）
        "org.osgi.framework.system.packages.extra",
        "example.osgi.greeter,com.chua.common.support.spi.annotations"));
launcher.installBundle(bundleJarUrl);                    // 安装并自动启动

Greeter greeter = ServiceProvider.of(Greeter.class).getExtension("hello");
String text = greeter.greet("world");                    // "Hello, world!"

launcher.uninstallBundle("example.osgi.greeter.a");      // 之后 getExtension("hello") 为空
launcher.stop();
```

Spring 宿主同样不需要按 bundle 配置：`plugin.osgi.server.enabled=true`
启框架后，bundle 启动（STARTED）即自动扫描发布、停止/卸载自动反注册，
消费方照常 `ServiceProvider.of(...).getExtension(...)`。

## 发现规则（宿主自动完成，bundle 无感）

1. bundle 启动时扫描其全部类中标注 `@Spi` 的可实例化类（数量上限见
   `plugin.osgi.spi.max-scan-classes`），并与 `META-INF/extensions` 索引并集兜底；
2. 每个实现按其业务接口发布为 OSGi 服务，并登记进宿主 `ServiceProvider`
   （名称取 `@Spi` 的全部别名，无别名时回落唯一名）；
3. 动态解析侧（`OsgiServiceResolver`）同样按 `@Spi` 口径产出定义，
   多别名 / `order` / `@SpiDefault` 与静态索引一致；
4. bundle 停止、更新、卸载时按同一登记关系同步摘除，不残留幽灵实现。

## 验收

见 `../harness/OsgiSpiLifecycle.java`（同目录探针）：真启 Felix，
依次断言「安装前查不到 → 启动后按名命中并真实调用 → 卸载后查不到」。
