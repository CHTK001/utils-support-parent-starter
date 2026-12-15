模块：utils-support-affinity-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-affinity-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：CPU 亲和绑定实现（FFM）：`ThreadAffinityProvider` SPI 的 `sched_setaffinity` / `SetThreadAffinityMask` 实现，供 `ThreadFlow` 在任务帧内绑核（本模块，utils-support-parent-starter/utils-support-core-parent/utils-support-affinity-starter）
- 依赖方向：上游（本模块依赖）`utils-support-common-starter`（契约 `ThreadAffinityProvider` / `CpuAffinityProvider`、`ServiceProvider`）、`slf4j-api`；下游（依赖本模块）无（宿主按需引入，未引入时 `ThreadFlow` 降级不绑核）
- 边界：归属本模块——操作系统亲和系统调用（FFM 直调，不含 JNA/JNI 编译链）、平台探测与编号归一化；不归属——「绑哪些核」的配置解析（归 common 的 `CpuAffinityProvider` SPI）、线程池创建与任务编排（归 common `ThreadFlow`）
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider`（别名 `ffm`）；无 Spring 装配（纯 utils 模块）
- 协作契约（与相邻模块）：提供 `ThreadAffinityProvider`（别名 `ffm`，实现 `FfmThreadAffinityProvider`）；消费 `ThreadFlow` 的 `AffinityHook` 调用（bind/unbind 成对）

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Windows 绑核（SetThreadAffinityMask，FFM） | 支持 | `FfmThreadAffinityProvider#bindWindows`；门户测试 `FfmThreadAffinityPortalTest#bindAndUnbindOnCurrentThreadWhenAvailable` 在本机 Windows 真绑核通过（2026-12-15） |
| Linux 绑核（sched_setaffinity，FFM） | 未实测 | `FfmThreadAffinityProvider#bindLinux` 代码就绪；本机为 Windows，未实测（需 Linux 机复跑同一门户测试） |
| 解绑恢复原掩码 | 支持 | `FfmThreadAffinityProvider#unbindCurrent`；同上门户测试在本机 Windows 通过 |
| 平台探测与降级（非 win/linux 不绑核） | 支持 | `detectPlatform` / `probe`；`available()=false` 时上层 `ThreadFlow` 静默降级 |
| 编号归一化与掩码编解码 | 支持 | `normalize` / `maskOf` / `cpusOf` / cpu_set 编解码；`FfmThreadAffinityPortalTest#normalizeAndMaskRoundTrip` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider | ffm | com.chua.affinity.support.FfmThreadAffinityProvider | utils-support-affinity-starter | 支持 | META-INF/extensions 索引登记；`ServiceProvider.of(ThreadAffinityProvider.class).getPriority()` 本机真取到并 `available()=true`、bind/unbind 真调用通过（探针 `temp/affinity-probe/Probe.java` 14/14、门户测试 4/4） |
| com.chua.common.support.concurrent.threadflow.CpuAffinityProvider | - | -（消费） | utils-support-affinity-starter | 未实测 | 本模块不直接消费该配置 SPI（由 common `ThreadFlow` 解析后传入 `bindCurrent(int[])`）；grep `CpuAffinityProvider` 在本模块源码 0 命中 |

## 4. 任务：已完成

- ~~新增 Affinity 模块与 FFM 亲和实现~~（2026-12-15，证据：`mvn -o compile` BUILD SUCCESS；`FfmThreadAffinityPortalTest` 4 run / 0 fail / 0 error / 0 skipped，@Test 4 一致；探针 `temp/affinity-probe/Probe.java` 14/14（Windows 本机 `affinity.available=true`、`bindCurrent(0)=true`、`unbindCurrent=true`）；十一文件 BOM=0 / U+FFFD=0）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- Linux 真机绑核未实测（原因：开发机为 Windows；前置：在 Linux 节点复跑 `FfmThreadAffinityPortalTest` 与探针，断言 `available()=true` 且 bind/unbind 成功）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`com.chua.affinity.support.FfmThreadAffinityProvider`（别名 `ffm`）；入口为 `ServiceProvider.of(ThreadAffinityProvider.class).getPriority()`，上层唯一调用方是 common `ThreadFlow` 的 `affinityBind/affinityUnbind`
- 当前有效口径：亲和只在平台线程任务帧内调用（虚拟线程不绑）；bind 保存调用前掩码、unbind 原样恢复，同一线程重复 bind 按当前掩码栈式保存（外层优先）；系统调用失败只打日志返回 `false`，不打断任务；Windows 无 `GetThreadAffinityMask` 导出，当前掩码由 `SetThreadAffinityMask` 返回值（previous mask）取得，勿再加该符号的探测（2026-12-15 实测：符号不存在）
- 易踩坑：`SymbolLookup.libraryLookup(name, Arena.global())` 在 JDK 25 为受限方法，宿主需 `--enable-native-access=ALL-UNNAMED`，否则 FFM 调用被拦；Linux `cpu_set_t` 按 little-endian 位图编码，`sched_setaffinity(0, ...)` 的 pid=0 表示当前线程
- 最近一次大任务结论：2026-12-15 新建模块并与 common `ThreadFlow` 链式门面（`cpus/poolSize/daemon/affinity` + `buildPool/buildScheduledPool/buildThread`）同批落地；common 侧 `ThreadFlowPortalTest` 6/6、本模块门户测试 4/4、探针 14/14 全过（见 §4）
