模块：utils-support-agnes-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-network-parent/utils-support-agnes-starter｜构建：pom.xml｜最后更新：2026-12-14

## 1. 模块说明

- 一句话定位：Agnes AI 自动注册集成（CDP 浏览器获取人机验证票据、PolledDirectory 全自动接收邮箱验证码），供注册链路宿主按需装配。
- 依赖方向：上游依赖 `utils-support-common-starter`（注册门面、CDP 浏览器、JSON 与目录轮询契约，均在 `com.chua.common.support.register` 包）；下游为注册宿主。
- 边界：门面契约归 common-starter，本模块只提供 Agnes 实现；不持有账号业务与邮箱业务。
- 装配入口：SPI 索引 `META-INF/extensions/com.chua.common.support.register.RegisterProvider`（实现类在已构建 jar 中）。
- 协作契约（与相邻模块）：实现 common 的 `RegisterProvider` SPI。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Agnes 自动注册（浏览器取票 + 邮箱验证码轮询） | 未实测 | 源码不在树上，仅 `target/` 已构建 jar 与本地仓制品；POM 已恢复、空源码 compile 通过，行为未复验 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.register.RegisterProvider | - | com.chua.agnes.support.AgnesRegisterProvider | utils-support-agnes-starter | 未实测 | 已构建 jar 内 SPI 索引登记（META-INF/extensions/com.chua.common.support.register.RegisterProvider）；源码缺失，待源码回填后探针复验 |

## 4. 任务：已完成

- ~~README 建设：如实标注「仅 pom、无源码、pom 描述能力未落地」与处置建议~~（2026-12-15，证据：`src/main/java/com/chua/agnes/support` 与 common `.../support/register` 均空目录、无 SPI 索引；根 README 描述同步改为「仅 pom、无源码」；编码 BOM=0/FFFD=0）

- ~~恢复模块 POM~~（2026-12-14，证据：POM 按已构建 jar 内嵌 POM 恢复；`mvn -o compile` 通过；坐标 `com.chua:utils-support-agnes-starter:4.0.0.51` 本地仓制品存在）

## 5. 任务：进行中

- 暂无

## 6. 任务：未完成

- 源码回填（原因：`src/main/java` 为空目录，3 个实现类仅存于已构建 jar；前置：从 jar 反编译或找回原始源码后入库并复跑门户测试）

## 7. 上下文说明（大任务后必更新）

- 关键类/入口：`AgnesRegisterProvider`、`AgnesBrowser`、`EmailCodeWatcher`（仅 jar 中，源码未入库）
- 当前有效口径：SPI 口径同全局（ServiceProvider + 索引，名称规范化大写）；门面契约在 common-starter
- 易踩坑：`src` 为空时 compile 仍绿（Maven 空模块），不能以编译绿当源码齐全；以 jar 条目清单为准
- 最近一次大任务结论：2026-12-14 恢复 POM 使 reactor 可解析；源码回填未做，功能标未实测
