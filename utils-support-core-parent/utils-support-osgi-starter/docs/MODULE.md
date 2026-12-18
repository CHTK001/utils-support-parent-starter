模块：utils-support-osgi-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter｜构建：pom.xml｜最后更新：2026-12-15

## 1. 模块说明

- 一句话定位：Utils Support OSGI Starter - Apache Felix Framework（utils-support-osgi-starter，utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter）
- 依赖方向：上游（本模块依赖）／下游（依赖本模块）
- 边界：归属本模块的业务／不归属（见规则.md R1/R2）
- 装配入口：无 Spring 装配入口（纯库；依据：无 AutoConfiguration.imports、无 @SpringBootApplication）
- 协作契约：提供 SPI：无；消费 SPI：com.chua.common.support.objects.acceptance.BeanAcceptance、com.chua.common.support.osgi.BundleApplication
- 协作契约（与相邻模块）：

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| 公开 API 包 com.chua.osgi.support.source | 支持 | 源码包 com.chua.osgi.support.source（8 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.osgi.support | 支持 | 源码包 com.chua.osgi.support（3 个 Java 文件）；无端点、无 SPI 索引 |
| 公开 API 包 com.chua.osgi.support.proxy | 支持 | 源码包 com.chua.osgi.support.proxy（2 个 Java 文件）；无端点、无 SPI 索引 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.objects.acceptance.BeanAcceptance | - | -（消费） | utils-support-osgi-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter/src/main/java/com/chua/osgi/support/register/impl/OsgiBeanDefinitionRegister.java |
| com.chua.common.support.osgi.BundleApplication | - | -（消费） | utils-support-osgi-starter | 支持 | ServiceProvider.of 调用：utils-support-parent-starter/utils-support-core-parent/utils-support-osgi-starter/src/main/java/com/chua/osgi/support/FelixOsgiLauncher.java |

## 4. 任务：已完成

- ~~全仓 `Class.forName` 收口到 `ReflectUtils`~~（2026-12-17，证据：本模块 1 处改为 `ReflectUtils.loadClass(className, false, loader)`（`SourceJavaCompiler`），保留 `ClassNotFoundException` 语义；`mvn -o -q compile -Dmaven.test.skip=true` EXIT=0；BOM=0/严格 UTF-8/U+FFFD=0）

- ~~功能矩阵与 SPI 矩阵扫描填充~~（2026-12-14，证据：源码扫描 SPI 索引/@Spi/端点/依赖，汇总 temp/module-fill-report.txt；gen-module-docs -Verify）

## 5. 任务：进行中

- ~~OSGi 按 id 多实例~~（2026-12-15，证据：真实 Felix 双实例探针 11/11（不同 id 并存、同 id 第二实例启动被拒且既有实例不间断、stop 只清本 id、resolver 只读 default）；compile/install EXIT=0）。结论：`FelixOsgiLauncher` 新增 `id` 字段（无参默认 `default`、`FelixOsgiLauncher(String)`、`setId` 仅框架创建前可改）；`start()` 认领改走 `OsgiLauncherHolder.register(id, this)`，认领失败走 `stopQuietlyAfterClaimFailure()` 停框架并原样上抛冲突（不覆盖既有实例）；`stop()` 按实例身份 `clear(id, this)` 释放；`getFrameworkStats()` 增 `id`。非 `default` 实例不进 `ServiceProvider` 动态视图（契约在 common-starter）。
- ~~无缝示例 bundle~~（2026-12-15，证据：真启探针 6/6）。结论：`src/acceptance/examples/` 落纯注解两件套——接口 `Greeter`（宿主侧）+ 实现 `HelloGreeter`（`@Spi("hello")`，无 Activator、无框架代码、零索引），`bundle-a/MANIFEST.MF` 只含符号名/版本/`Import-Package`/`DynamicImport-Package`；示例 README 写齐宿主侧装配（含 `system.packages.extra` 必须同时导出接口包与注解包）。打包坑：标准 `jar --create` 会重写 manifest 丢掉 Bundle 头，必须手写 manifest 以 `--no-manifest` 打包或解包替换。
- ~~纯 Java 无缝下沉~~（2026-12-15，证据：纯 Java 探针 8/8（只 `new+start+install` 无 Spring）；关闭开关探针 PASS（`chua.osgi.spi.auto-publish=false` 时不发布、不进 `ServiceProvider`）；Spring 路径回归 6/6 无双挂）。结论：发现/发布/桥接主体下沉本模块 `com.chua.osgi.support.publish`（`BundleSpiAutoPublisher`/`HostSpiRegistryBridge`/`FelixServicePublisher` 纯 Java）；`FelixOsgiLauncher.start()` 内置同实例自动发布（字段 `autoPublisher/servicePublisher`，配置键 `chua.osgi.spi.auto-publish`/`chua.osgi.spi.max-scan-classes`，`setAutoPublishSpi` 启动后动态生效，`stop()` 统一销毁），Spring 侧只同步配置不另挂第二套。

## 6. 任务：未完成

- 暂无

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：com.chua.osgi.support、com.chua.osgi.support.proxy、com.chua.osgi.support.source
- 当前有效口径：SPI 口径：ServiceProvider + META-INF/extensions 索引 + @Spi，名称规范化大写（全局 §SPI 口径）；直接依赖 1 个内部模块
- 易踩坑：OSGi 按 id 多实例（2026-12-15）：`OsgiLauncherHolder` 是 `Map<id,启动器>` 不是单例槽，同 id 第二次 `register/start` 响亮失败不覆盖；旧无参入口全回落 `default`；`ServiceProvider` 只集成 `default`，非默认框架的服务不进全局 SPI 表（显式构造 `OsgiServiceResolver(id)` 才读）；`FelixOsgiLauncher.setId` 仅框架创建前可改。Spring 装配当前仍单实例（`plugin.osgi.id` 缺省 `default`），多框架宿主需自行按 Bean 取用并显式装配。
- 最近一次大任务结论：2026-12-16 194 现场复验（`D:\monitor\boot.log` PID 51024）确认本模块内置发布器已在生产宿主生效：`c.chua.osgi.support.FelixOsgiLauncher: [osgi] 内置 SPI 自动发布已启用 (id=default, maxScanClasses=2000)` + `OSGI framework started successfully (id=default)`，且 Spring 侧薄委托打印「复用框架内置 SPI 自动发布器」证明未双挂；此前 2026-12-15 发布链下沉 + 按 id 多实例（证据：纯 Java 探针 8/8、Spring 回归 6/6、双实例 11/11、门户 9/9）；此前 2026-12-14 批量扫描填充 §1/§2/§3/§7（证据：temp/module-fill-report.txt；ops/gen-module-docs.ps1 -Verify）
- 扩展文档（本模块，自动生成）：[`docs/architecture.md`](architecture.md)（架构图 + 使用流程）、[`docs/dependencies.md`](dependencies.md)（上游/下游/外部 starter）、[`docs/annotations.md`](annotations.md)（注解清单与用法）、[`docs/configuration.md`](configuration.md)（`@ConfigurationProperties` 全量字段）、[`docs/beans.md`](beans.md)（`@Bean` 清单与条件）
