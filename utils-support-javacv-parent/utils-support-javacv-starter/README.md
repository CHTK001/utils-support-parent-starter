# utils-support-javacv-starter

JavaCPP 原生承载实现：为 `utils-support-common-starter` 的 Mat / Numpy / SystemOperations 三个门户提供 `javacpp` SPI 实现。**只依赖 `org.bytedeco:javacpp`**——不引 javacv / opencv / numpy 任何预设，也不需要任何原生库加载（`Pointer` 内部会自动解包 javacpp 自带的 JNI 库）。

## 坐标

```xml
<dependency>
    <groupId>com.chua</groupId>
    <artifactId>utils-support-javacv-starter</artifactId>
    <version>4.0.0.51</version>
</dependency>
```

## 提供的 SPI

| 接口（门户） | 别名 | 实现类 | 承载 |
| --- | --- | --- | --- |
| `com.chua.common.support.image.MatFactory` | `javacpp` | `com.chua.javacv.support.JavacppMatFactory` | `org.bytedeco.javacpp.BytePointer` |
| `com.chua.common.support.math.NumpyFactory` | `javacpp` | `com.chua.javacv.support.JavacppNumpyFactory` | `org.bytedeco.javacpp.BytePointer` |
| `com.chua.common.support.cmd.SystemOperations` | `javacpp` | `com.chua.javacv.support.JavacppSystemOperations` | `org.bytedeco.javacpp.tools.CommandExecutor` |

索引位于 `src/main/resources/META-INF/extensions/` 下，文件名等于接口全限定名。

## 主入口：门户静态方法

调用方**只接触门户类型**，不感知内部实现。

### Mat

```java
import com.chua.common.support.image.Mat;
import com.chua.common.support.image.MatFactory;
import com.chua.common.support.image.MatType;

byte[] rgb = /* 行优先 BGR 像素 */;
try (Mat m = MatFactory.fromBytes(rgb, 480, 640, 3, MatType.UINT8)) {
    try (Mat half = m.resize(320, 240)) {
        try (Mat gray = half.convertTo(MatType.FLOAT32)) {
            byte[] bytes = gray.data();   // 副本，修改不影响底层
        }
    }
}
```

要点：

- 所有派生 Mat（`crop` / `resize` / `convertTo` / `clone`）都产出**新实例**，必须单独 `close()`。
- `MatFactory.create(...)` 返回的 Mat 全部字节为 0（内部 `BytePointer.zero()` 保证）。
- `close()` 幂等；重复 `close()` 不会抛异常。

### Numpy

```java
import com.chua.common.support.math.Numpy;
import com.chua.common.support.math.NumpyFactory;
import com.chua.common.support.image.MatType;

try (Numpy n = NumpyFactory.zeros(MatType.FLOAT64, 4, 4)) {
    n.put(new double[]{ 1, 2, 3, 4,  5, 6, 7, 8,
                        9, 10, 11, 12, 13, 14, 15, 16 });
    double[] values = n.toDoubleArray();
}

try (Numpy vec = NumpyFactory.fromDoubleArray(new double[]{ 3.25, -2 })) {
    int[] ints = vec.toIntArray();
}
```

要点：元素按 C 顺序（行优先）存放在 native 堆上；读写全部经副本，不暴露 native 指针。`shape` 长度 1~4。

### SystemOperations

```java
import com.chua.common.support.cmd.SystemOperations;
import com.chua.common.support.spi.ServiceProvider;

SystemOperations ops = ServiceProvider.of(SystemOperations.class).getExtension("javacpp");
SystemOperations.Result res = ops.run("pwsh -NoProfile -Command \"Get-Location\"");
if (res.success()) {
    System.out.println("exit=" + res.exitCode() + " elapsed=" + res.elapsed());
}
```

要点（设计边界）：

- 底层是 `org.bytedeco.javacpp.tools.CommandExecutor`，固定走 `ProcessBuilder.inheritIO()`——子进程 stdout/stderr **直接转发到当前进程控制台**，因此 `Result.stdout()` / `Result.stderr()` **恒为空串**。需要捕获输出请使用支持 capture 的其它实现。
- `run(argv, cwd, env, timeout)` 指定超时时，到点会**中断当前执行线程**并返回 `exitCode = -1`；受 `inheritIO` 限制，超时只能停止等待、**不能终止子进程**。
- `SystemOperations.split(...)` 静态方法提供轻量 argv 切分（单引号 + 双引号包裹 + 空白分隔）。

## 与 opencv 实现共存

`utils-support-deeplearning-opencv-starter` 也注册了 `MatFactory` 的 `opencv` 实现（order = 50）。两个模块同时存在时：

| 调用 | 行为 |
| --- | --- |
| `MatFactory.provider()` | 返回 **javacpp**（order = 100）——不需要 opencv 原生库 |
| `MatFactory.provider("javacpp")` | 显式 javacpp |
| `MatFactory.provider("opencv")` | 显式 opencv（会自动 `nu.pattern.OpenCV.loadLocally()`） |

**显式优于隐式**：需要 opencv 算法（canny / pnp / haar 等）请显式取 `"opencv"`；只做像素级搬运/格式转换请用默认（javacpp）。

## 不支持 / 已知边界

- **numpy 原生预设**：离线仓 `org.bytedeco:numpy` 仅有 `1.22.2-1.5.7`，与 javacpp 1.5.14 版本不兼容，故不引；当前用 `BytePointer` 承载已满足读写需求。
- **图像算法**：本模块不做 canny / haar / pnp 等，归 `utils-support-deeplearning-opencv-starter`。
- **捕获 stdout/stderr**：见上文 `SystemOperations` 段落。

## 构建

```bash
mvn -o clean compile -pl utils-support-javacv-parent/utils-support-javacv-starter -am -Dmaven.test.skip=true
```

详见模块文档 [docs/MODULE.md](docs/MODULE.md)。
