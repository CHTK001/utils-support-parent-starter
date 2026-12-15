# utils-support-osgi-bundle-starter

宿主与插件共享的 OSGi 契约，全部类型仅依赖 JDK。该模块提供生命周期、服务注册和框架管理接口，不携带 Felix、Spring 或 SSH 服务端。

## 安装

宿主使用普通依赖。插件由宿主提供这些类型，插件 POM 使用 `provided`，并在 bundle 清单中导入契约包，避免打包第二份接口：

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-osgi-bundle-starter</artifactId>
    <version>4.0.0.51</version>
    <scope>provided</scope>
</dependency>
```

## 注册和释放服务

```java
import com.chua.common.support.osgi.BundleApplication;
import com.chua.common.support.osgi.BundleContext;

public class GreetingApplication implements BundleApplication {
    private final Runnable greeting = () -> System.out.println("hello");

    @Override
    public void onBundleStart(BundleContext context) {
        context.registerService(Runnable.class, greeting);
    }

    @Override
    public void onBundleStop(BundleContext context) {
        context.unregisterService(Runnable.class, greeting);
    }
}
```

宿主负责发现应用并调用生命周期。宿主侧通过 `OsgiLauncherHolder` 按 id 取启动器（缺省 `default`），再安装、启动、查询或卸载 bundle：

```java
import com.chua.common.support.osgi.OsgiBundle;
import com.chua.common.support.osgi.OsgiLauncher;
import com.chua.common.support.osgi.OsgiLauncherHolder;

OsgiLauncher launcher = OsgiLauncherHolder.requireInstance();
OsgiBundle bundle = launcher.installBundle("file:/opt/plugins/greeting.jar", false);
bundle.start();
System.out.println(bundle.getSymbolicName() + " -> " + bundle.getState());

// 取得插件注册的服务；实例由框架持有，使用完按类型释放引用
Runnable greeting = launcher.getService(Runnable.class);
if (greeting != null) {
    greeting.run();
}
launcher.releaseServices(Runnable.class);
launcher.uninstallBundle("com.example.greeting");
```

`installBundle(url, autoStart)` 的第二个参数表示安装后是否立即启动；默认实现的 `installBundle(url)` 是否自动启动由实现决定。`updateBundle(name, null)` 尽量原位置热升级，失败抛异常而不是静默回退。`OsgiLauncherHolder` 按 id 持有实例（缺省 `default`），同一个 id 只允许创建一个实例，未注册时 `requireInstance()` 抛 `IllegalStateException`。

具体发现和打包方式见 [OSGi 实现模块](../utils-support-osgi-starter/README.md)，仅创建上述类不会自行启动框架。

## 常用契约

- `BundleApplication`：插件启动、停止回调。
- `BundleContext`：`registerService` 可带属性；`getService` / `getServices` 查询服务，`getServiceTypes` 枚举类型，`getBundle` 查已安装 bundle，`refresh` 刷新视图。
- `unregisterService(type, service)` 按实例身份注销，应传回注册时的同一对象；返回值表示是否实际注销。
- `OsgiLauncher` / `OsgiBundle`：框架操作与 bundle 状态视图；`BundleLifecycleListener`、`ServiceChangeListener`、`ServiceChangeEvent` 提供变更通知。
- `OsgiServiceDescriptor`：服务注册表单项（`typeName`、`pid`、`instance`、只读属性），`ranking()` 读 `service.ranking`（越大越优先），`osgiServiceId()` 读 `service.id`；`OsgiLauncher.getServiceDescriptors()` 可枚举完整注册表而不是按类型过滤。
- `OsgiLauncherHolder`：按 id 持有启动器（`register` / `get(id)` / `require(id)` / `isActive(id)` / `clear(id)`，无参版本回落 `default`；`ids()` / `getAll()` 枚举全部实例）。
- `DynamicSpiResolver`：动态 SPI 解析契约，供宿主桥接框架当前服务视图。

宿主必须导出 `com.chua.common.support.osgi`，业务服务接口也必须由共享 API bundle 导出。服务可能随插件卸载而消失，消费端应处理查询为空和生命周期变化。

[返回核心目录](../README.md) · [返回总目录](../../README.md)
