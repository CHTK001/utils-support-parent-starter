# utils-support-affinity-starter

> CPU 亲和绑定实现：`ThreadAffinityProvider` SPI 的三方 OpenHFT affinity（JNA 跨平台）实现，供 `ThreadFlow` 在任务帧内绑核。版本 `4.0.0.51`｜JDK `25`｜包名 `com.chua.affinity.support`

---

## 1. 模块定位

- 本模块只实现契约 `com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider`（别名 `openhft`），不自写 FFM/JNI。
- 跨平台系统调用下沉三方 `net.openhft:affinity`（2026.2，自带 Windows/Linux/OSX/Solaris 的 JNA 实现）；JNA/JNA-platform 由其 POM 传递，本模块不重复声明。
- 「绑哪些核」的配置解析归 common 的 `CpuAffinityProvider` SPI（系统属性 `chua.threadflow.cpus`）；线程池创建与任务编排归 common `ThreadFlow`。本模块只做契约适配：编号归一化、bind 前保存掩码、unbind 原样恢复。

## 2. 核心 API 与速查表

| 能力 | 方法 | 说明 |
|---|---|---|
| 能力探测 | `available()` | 三方实现非空实现且 JNA 就绪时为 `true`（结果缓存，只探一次） |
| 绑核 | `bindCurrent(int[])` | 把当前线程绑到逻辑 CPU 集；空/越界/负数直接返回 `false` |
| 解绑 | `unbindCurrent()` | 恢复 bind 前掩码；从未绑核时返回 `false` |

> 恢复语义不用三方 `Affinity.resetToBaseAffinity()`——它回的是进程基线掩码（`AffinityLock.BASE_AFFINITY`），不是本线程 bind 前的掩码。嵌套任务或宿主预绑核场景下会冲掉外层绑定，故本实现用 `ThreadLocal` 按线程保存 bind 前的 `BitSet`，成对进出。

## 3. 快速开始

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-affinity-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

```java
import com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider;
import com.chua.common.support.concurrent.threadflow.ThreadFlow;
import com.chua.common.support.spi.ServiceProvider;

// 直接经 SPI 取实现（不要 new 实现类，宿主换实现时入口不变）
ThreadAffinityProvider provider = ServiceProvider.of(ThreadAffinityProvider.class).getPriority();

// 或经 ThreadFlow 链式门面（亲和仅在平台线程任务帧内生效，虚拟线程不绑）
ThreadFlow.of("work").executorType(ThreadExecutorType.PLATFORM).cpus(0, 2).addTask(() -> { /* 业务 */ }).execute();
```

宿主启动参数建议带 `--enable-native-access=ALL-UNNAMED`（JNA 在 JDK 25 的受限方法警告）；缺了只是警告，绑核本身可用。

## 4. 配置项

| 配置 | 说明 |
|---|---|
| `-Dchua.threadflow.cpus=0,2,4` | 逻辑 CPU 编号（逗号分隔，允许空格），由 common `CpuAffinityProvider` 解析；未配置表示不绑核 |
| `ThreadFlow.cpus(int...)` | 显式指定优先于系统属性；`affinity(false)` 关闭绑核 |

## 5. 实现边界

- Windows 绑核经三方 `WindowsJNAAffinity`，本机 Windows 已实测（bind/unbind 真调用通过）。
- Linux 绑核经三方 `LinuxJNAAffinity`（`sched_setaffinity`），代码就绪但开发者机为 Windows，标**未实测**（需 Linux 节点复跑门户测试）。
- 三方 `Affinity.setAffinity` 无失败返回值，成败以回读 `getAffinity()` 是否等于目标为准；系统调用失败只打日志返回 `false`，不打断任务，`ThreadFlow` 据此降级为不绑核。
- 无 Spring 装配（纯 utils 模块）；SPI 索引 `META-INF/extensions/com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider`（别名 `openhft`）。
