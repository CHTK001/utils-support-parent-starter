模块：utils-support-affinity-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-runtime-parent/utils-support-affinity-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：CPU 亲和绑定实现：`ThreadAffinityProvider` SPI 的三方 OpenHFT affinity（JNA 跨平台）实现，供 `ThreadFlow` 在任务帧内绑核（本模块，utils-support-parent-starter/utils-support-runtime-parent/utils-support-affinity-starter；2026-12-15 自 core-parent 迁入）
- 依赖方向：上游（本模块依赖）`utils-support-common-starter`（契约 `ThreadAffinityProvider` / `CpuAffinityProvider`、`ServiceProvider`）、`net.openhft:affinity`（2026.2，JNA/JNA-platform 由其传递）、`slf4j-api`；下游（依赖本模块）无（宿主按需引入，未引入时 `ThreadFlow` 降级不绑核）
- 边界：归属本模块——契约适配（编号归一化、bind 前保存掩码、unbind 恢复）、三方可用性探测；不归属——跨平台系统调用本身（下沉 `net.openhft:affinity`，本模块不自写 FFM/JNI）、「绑哪些核」的配置解析（归 common 的 `CpuAffinityProvider` SPI）、线程池创建与任务编排（归 common `ThreadFlow`）
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider`（别名 `openhft`）；无 Spring 装配（纯 utils 模块）
- 协作契约（与相邻模块）：提供 `ThreadAffinityProvider`（别名 `openhft`，实现 `OpenHftThreadAffinityProvider`）；消费 `ThreadFlow` 的 `AffinityHook` 调用（bind/unbind 成对）

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Windows 绑核（三方 WindowsJNAAffinity，JNA） | 支持 | `OpenHftThreadAffinityProvider#bindCurrent`；门户测试 `OpenHftThreadAffinityPortalTest#bindAndUnbindOnCurrentThreadWhenAvailable` 在本机 Windows 真绑核通过（2026-12-15）；三方探针 `temp/affinity-probe/OpenHftProbe.java` worker `set(0)` 后回读 `{0}` |
| Linux 绑核（三方 LinuxJNAAffinity，JNA） | 支持 | 2026-12-16 于 `192.168.200.200` Docker（Engine 29.1.3 / Linux 7.0.0-48）真机验证：`impl=net.openhft.affinity.impl.LinuxJNAAffinity`、`available()=true`、`bindCurrent([0])` 后进程掩码 `{0,1,2,3}`→`{0}`、`unbindCurrent()` 精确恢复；探针 `temp/affinity-probe/LinuxProbe.java` 12/12，原始输出 `temp/affinity-probe/linux-verify-result.md` |
| 解绑恢复 bind 前掩码 | 支持 | `OpenHftThreadAffinityProvider#unbindCurrent`（ThreadLocal 保存 bind 前 `BitSet` 原样恢复；不用三方 `resetToBaseAffinity`——它回进程基线而非 bind 前掩码）；同上门户测试在本机 Windows 通过 |
| 平台探测与降级（三方不可用时不绑核） | 支持 | `probe`（`NullAffinity` / `isJNAAvailable=false` 判不可用）；`available()=false` 时上层 `ThreadFlow` 静默降级 |
| 编号归一化 | 支持 | `normalize`；`OpenHftThreadAffinityPortalTest#normalizeDropsInvalidAndDuplicates` |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.concurrent.threadflow.ThreadAffinityProvider | openhft | com.chua.affinity.support.OpenHftThreadAffinityProvider | utils-support-affinity-starter | 支持 | META-INF/extensions 索引登记；`ServiceProvider.of(ThreadAffinityProvider.class).getPriority()` 本机真取到并 `available()=true`、bind/unbind 真调用通过（探针 `temp/affinity-probe/Probe.java` 14/14、门户测试 4/4） |
| com.chua.common.support.concurrent.threadflow.CpuAffinityProvider | - | -（消费） | utils-support-affinity-starter | 支持 | 本模块不直接消费该配置 SPI（由 common `ThreadFlow` 解析后传入 `bindCurrent(int[])`）；Linux 探针经 SPI 取到 `SystemPropertyCpuAffinityProvider` 且未配置时为空集（不绑核），见 `temp/affinity-probe/linux-verify-result.md` |

## 4. 任务：已完成

- ~~按 2026-12-24 JUnit 功能结论红线清理弱用例~~（2026-12-24，证据：删除 `OpenHftThreadAffinityPortalTest#providerIsReachableThroughSpi`（仅 `assertNotNull` SPI 取用），保留真绑核/解绑、编号归一化、空与非法 CPU 拒绝三个行为用例；`mvn -o -f utils-support-parent-starter/pom.xml -pl utils-support-runtime-parent/utils-support-affinity-starter test -Dtest=OpenHftThreadAffinityPortalTest -Dmaven.test.skip=false -DskipTests=false`：Tests run: 3, Failures: 0, Errors: 0, Skipped: 0，与 `@Test` 3 一致）
- ~~新增 Affinity 模块与亲和实现~~（2026-12-15，证据：`mvn -o compile` BUILD SUCCESS；门户测试 4 run / 0 fail / 0 error / 0 skipped，@Test 4 一致；探针 `temp/affinity-probe/Probe.java` 14/14（Windows 本机 `affinity.available=true`、`bindCurrent(0)=true`、`unbindCurrent=true`）；十一文件 BOM=0 / U+FFFD=0）
- ~~跨平台下沉三方：Affinity 实现由 FFM 自写改为 OpenHFT affinity（JNA），删 FFM 类与测试，根 POM dependencyManagement 单源登记 2026.2~~（2026-12-15，证据：`mvn -o clean test` BUILD SUCCESS（`OpenHftThreadAffinityPortalTest` 4/4）；探针 14/14 复跑 provider=`OpenHftThreadAffinityProvider` 全过；三方探针 `OpenHftProbe` worker 绑核回读 `{0}`、主线程掩码不变；四文件 BOM=0 / U+FFFD=0）
- ~~模块自 core-parent 迁入 extra-parent（坐标不变，父 POM 改 extra-parent，core-parent 登记删除）~~（2026-12-15，证据：新路径 `mvn -o clean test` BUILD SUCCESS（`OpenHftThreadAffinityPortalTest` 4/4）；源码五文件全在新路径（实现类 6874B、索引、测试、pom、MODULE.md））
- ~~JNA 版本对齐（三方 affinity 传递 5.5.0 → 根单源 5.19.1）~~（2026-12-15，证据：`dependency:tree -Dincludes=net.java.dev.jna:*` 显示 `jna:5.19.1` / `jna-platform:5.19.1`；`mvn -o clean test` 4/4；安装包侧 jar 探针 `JarProbe` 以 `common-starter.jar + affinity-starter.jar + 真实依赖链` 实测 `available=true`、`bind=true unbind=true`（不只 target/classes 生效）；根 `mvn -o validate` BUILD SUCCESS）
- ~~Linux 真机绑核验证（`192.168.200.200` Docker，安装包 jar + 真实依赖链）~~（2026-12-16，证据：Docker Engine 29.1.3 / Linux 7.0.0-48 / Temurin 25.0.5.1；`impl=LinuxJNAAffinity`、`available=true`、掩码 `{0,1,2,3}`→bind(0)→`{0}`→unbind→`{0,1,2,3}`；探针 `LinuxProbe` 12 run / 0 fail；原始输出 `temp/affinity-probe/linux-verify-result.md`；容器与镜像验后删除）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 暂无（Linux 真机绑核已于 2026-12-16 验证，见 §4/§2）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`com.chua.affinity.support.OpenHftThreadAffinityProvider`（别名 `openhft`）；入口为 `ServiceProvider.of(ThreadAffinityProvider.class).getPriority()`，上层唯一调用方是 common `ThreadFlow` 的 `affinityBind/affinityUnbind`
- 当前有效口径：跨平台系统调用全部由三方 `net.openhft:affinity`（JNA）承担，本模块不自写原生调用；亲和只在平台线程任务帧内调用（虚拟线程不绑）；bind 保存调用前 `BitSet`、unbind 原样恢复（不用三方 `resetToBaseAffinity`，它回进程基线）；系统调用失败只打日志返回 `false`，不打断任务
- 易踩坑：三方 `Affinity.setAffinity` 无失败返回值，成败以回读 `getAffinity()` 是否等于目标为准；宿主需 `--enable-native-access=ALL-UNNAMED`（JNA 在 JDK 25 的受限方法警告），缺了只是警告、绑核本身可用。**JNA 必须显式钉 5.19.1**：`net.openhft:affinity:2026.2` 传递的是 2019 年的 JNA 5.5.0，只在模块 pom 显式声明才能套用根 POM `${jna.version}`（dependencyManagement 只管版本、不加依赖）；验活必须用「安装包 jar + 模块真实依赖链」跑 `ServiceProvider`，用 `target/classes` 或漏掉 JNA 的 classpath 都会得到 `available=false` 的假结论。
- 最近一次大任务结论：2026-12-15 新建模块并与 common `ThreadFlow` 链式门面（`cpus/poolSize/daemon/affinity` + `buildPool/buildScheduledPool/buildThread`）同批落地；同日按用户口径把实现由 FFM 自写改为三方 OpenHFT；2026-12-16 在 `192.168.200.200` Docker（Linux 7.0.0-48 / Temurin 25）以**安装包 jar + 真实依赖链**完成端到端验证（`LinuxJNAAffinity`、掩码 `{0,1,2,3}`→`{0}`→恢复，探针 12/12），Linux 由「未实测」转「支持」；Windows 侧此前已 14/14 + 4/4 全过
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
