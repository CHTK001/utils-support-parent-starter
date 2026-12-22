模块：utils-support-javacv-starter｜仓库：utils-support-parent-starter｜路径：utils-support-parent-starter/utils-support-javacv-parent/utils-support-javacv-starter｜构建：pom.xml｜最后更新：2026-12-23

## 1. 模块说明

- 一句话定位：JavaCPP 原生承载实现——为 common-starter 的 Mat / Numpy / SystemOperations 三个门户提供 `javacpp` SPI 实现；只依赖 `org.bytedeco:javacpp`（不引 javacv / opencv / numpy 任何预设）。
- 依赖方向：上游 `utils-support-common-starter`（门户契约 + SPI 框架）与 `org.bytedeco:javacpp`（原生指针与 CommandExecutor）；下游为业务调用方（只消费 common 门户类型，不感知本模块内部类）。
- 边界：本模块不做图像算法（canny/haar 等）、不做 numpy 原生预设（离线仓 `org.bytedeco:numpy` 仅 1.22.2-1.5.7 与 javacpp 1.5.14 不兼容，不引）；只承载像素字节的存取与形态操作。
- 装配入口：SPI 索引 `META-INF/extensions/{com.chua.common.support.image.MatFactory, com.chua.common.support.math.NumpyFactory, com.chua.common.support.cmd.SystemOperations}`，各一行 `javacpp=<实现类FQN>`。
- 与相邻模块的协作契约：`MatFactory.provider("javacpp")` / `NumpyFactory.provider("javacpp")` / `ServiceProvider.of(SystemOperations.class).getExtension("javacpp")`；opencv 侧 `OpencvMatFactory`（order=50）与本模块 `JavacppMatFactory`（order=100）共注册时 javacpp 优先（不需 opencv 原生库）。

## 2. 功能矩阵

| 功能 | 状态 | 依据 |
| --- | --- | --- |
| Mat 门面：create / fromBytes / data / putRows / crop / resize / convertTo / clone / close 幂等 | 支持 | `JavacppMat.java`；行为探针 `temp/javacv-shadow/probe/JavacvProbe.java` 28/28（2026-12-23） |
| Numpy 门面：zeros / fromDoubleArray / toDoubleArray / toFloatArray / toIntArray / put / clone / close 幂等 | 支持 | `JavacppNumpy.java`；同上探针 |
| SystemOperations：run(argv) / run(argv, cwd, env) / run(argv, cwd, env, timeout) / split | 支持 | `JavacppSystemOperations.java`（JavaCPP `CommandExecutor` + 超时中断）；同上探针（真实 pwsh 子进程） |
| SystemOperations 捕获 stdout/stderr | 不支持 | `CommandExecutor` 固定 `inheritIO()`，输出直接转发当前进程控制台；`Result.stdout()/stderr()` 恒空串（设计边界，javadoc 已注明） |
| numpy 原生预设 | 不支持 | 离线仓仅 `org.bytedeco:numpy:1.22.2-1.5.7`，与 javacpp 1.5.14 版本不兼容；接入需等上游发布匹配版本 |
| opencv 算法（canny / haar / pnp 等） | 不支持 | 归 `utils-support-deeplearning-opencv-starter`（openpnp opencv 4.9）；本模块只承载字节 |
| Mat pnp（solvePnP） | 未实测 | 门户 `Mat` 未声明 pnp 方法；需要时由 opencv 侧扩展 |

## 3. SPI 支持矩阵

| SPI 接口 | 别名 | 实现类 | 所在模块 | 状态 | 依据 |
| --- | --- | --- | --- | --- | --- |
| com.chua.common.support.image.MatFactory | javacpp | com.chua.javacv.support.JavacppMatFactory | 本模块 | 支持 | 索引 `META-INF/extensions/com.chua.common.support.image.MatFactory`；探针 PASS |
| com.chua.common.support.math.NumpyFactory | javacpp | com.chua.javacv.support.JavacppNumpyFactory | 本模块 | 支持 | 索引 `META-INF/extensions/com.chua.common.support.math.NumpyFactory`；探针 PASS |
| com.chua.common.support.cmd.SystemOperations | javacpp | com.chua.javacv.support.JavacppSystemOperations | 本模块 | 支持 | 索引 `META-INF/extensions/com.chua.common.support.cmd.SystemOperations`；探针 PASS（真实 pwsh） |

（消费：无——本模块不消费其它 SPI。）

## 4. 任务：已完成

- ~~Mat / Numpy / SystemOperations 三个门户的 javacpp SPI 实现~~（2026-12-23，证据：`mvn -o clean compile -pl utils-support-javacv-parent/utils-support-javacv-starter -am` EXIT=0；行为探针 28/28 PASS 含 SPI 注册、Mat/Numpy 全操作、close 幂等、真实 pwsh 子进程执行）

## 5. 任务：进行中

- 无

## 6. 任务：未完成

- numpy 原生预设（阻塞：上游 `org.bytedeco:numpy` 无与 javacpp 1.5.14 匹配的版本；当前用 BytePointer 承载已满足读写需求）

## 7. 上下文说明（大任务后必更新）

- 关键类：`JavacppMat`（BytePointer 承载像素，`Pointer.zero()` 保证 `create` 清零——`new BytePointer(size)` 不清零，这是探针抓到的第一个真缺陷）、`JavacppNumpy`（BytePointer 承载 C 顺序元素）、`JavacppSystemOperations`（CommandExecutor + 超时定时器中断当前线程；`awaitCompletion` 抛 `InterruptedException` 必须在无超时分支单独 catch）。
- common 侧两个 Factory 的静态入口与实例覆盖点已分离命名（`create`/`fromBytes` 静态 vs `doCreate`/`doFromBytes` 实例），避免静态方法调自身形成无限递归；实现类必须覆盖 `doXxx` 而非同名的实例方法。
- `MatFactory` / `NumpyFactory` 从 `final + private 构造器` 改为 `开放继承 + protected 构造器`，否则 SPI 实现类无法继承——这是本轮 common 契约的必要调整。
- SPI 索引文件名 = 接口全限定名；`@Spi(value = "javacpp", order = 100)` 使本模块在 opencv（order=50）同注册时优先，调用方按名可显式选择。
- opencv 侧实现 `OpencvMatFactory` 落 `utils-support-deeplearning-opencv-starter`，真实原生库（openpnp `nu.pattern.OpenCV.loadLocally()`）行为探针 15/15 PASS；`Mat.zeros` 造空 Mat、非 8U 类型读值需 `get(row,col)` 逐元素。
- 探针与运行脚本在 `temp/javacv-shadow/`（可随时清理）：`build-all.ps1`（影子编译+validate+两模块 compile）、`run-probe.ps1`（javacpp 28 项）、`run-opencv-probe.ps1`（opencv 15 项）。
