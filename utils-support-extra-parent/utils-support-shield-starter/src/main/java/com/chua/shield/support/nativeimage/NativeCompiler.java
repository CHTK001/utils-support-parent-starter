package com.chua.shield.support.nativeimage;

import com.chua.shield.support.ShieldException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 打包期 C 编译器调用：把 {@link NativeMethodCompiler} 生成的 C 源码编译成当前平台的原生库
 * （Windows {@code .dll} / Linux {@code .so} / macOS {@code .dylib}）。
 *
 * <p>编译器查找顺序：系统属性 {@code shield.cc} → 环境变量 {@code SHIELD_CC} → PATH 中的
 * {@code gcc}/{@code clang}/{@code cc} → Windows 常见 MinGW 路径。找不到编译器时打包直接失败，
 * 不做静默降级。</p>
 */
public final class NativeCompiler {

    private NativeCompiler() {
    }

    /**
     * 当前平台原生库后缀。
     */
    public static String librarySuffix() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return ".dll";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return ".dylib";
        }
        return ".so";
    }

    /**
     * 是否存在可用的 C 编译器（测试/CLI 预检用）。
     */
    public static boolean isAvailable() {
        return findCompiler() != null;
    }

    /**
     * 把 C 源码编译成原生库字节。
     *
     * @param id      VM/原生函数标识（用于临时文件名与符号名）
     * @param cSource 完整 C 源码（包含 {@code shield_native_<id>} 导出函数）
     */
    public static byte[] compile(String id, String cSource) {
        String compiler = findCompiler();
        if (compiler == null) {
            throw new ShieldException("未找到 C 编译器（gcc/clang/cc）；native 方法编译需要本地 C 工具链，"
                    + "可用 -Dshield.cc=<path> 或环境变量 SHIELD_CC 指定");
        }
        Path dir = null;
        try {
            dir = Files.createTempDirectory("chua-shield-native-");
            Path source = dir.resolve("shield_native_" + id + ".c");
            Files.writeString(source, cSource, StandardCharsets.UTF_8);
            Path library = dir.resolve("shield_native_" + id + librarySuffix());
            List<String> command = new ArrayList<>();
            command.add(compiler);
            command.add("-O2");
            command.add("-shared");
            if (!librarySuffix().equals(".dll")) {
                command.add("-fPIC");
            }
            command.add("-o");
            command.add(library.toString());
            command.add(source.toString());
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            Process process = builder.start();
            String output;
            try (var in = process.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new ShieldException("C 编译器超时：" + compiler);
            }
            if (process.exitValue() != 0) {
                throw new ShieldException("C 编译器失败(" + process.exitValue() + ")：" + output.trim());
            }
            if (!Files.isRegularFile(library)) {
                throw new ShieldException("C 编译器未产出原生库：" + library + " " + output.trim());
            }
            return Files.readAllBytes(library);
        } catch (IOException e) {
            throw new ShieldException("调用 C 编译器失败：" + compiler, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ShieldException("调用 C 编译器被中断", e);
        } finally {
            deleteTree(dir);
        }
    }

    private static void deleteTree(Path dir) {
        if (dir == null) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 忽略清理失败
                }
            });
        } catch (IOException ignored) {
            // 忽略清理失败
        }
    }

    private static String findCompiler() {
        String property = System.getProperty("shield.cc");
        if (property != null && !property.isBlank() && usable(property.trim())) {
            return property.trim();
        }
        String env = System.getenv("SHIELD_CC");
        if (env != null && !env.isBlank() && usable(env.trim())) {
            return env.trim();
        }
        List<String> candidates = new ArrayList<>(List.of("gcc", "clang", "cc"));
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            candidates.add("C:/Strawberry/c/bin/gcc.exe");
            candidates.add("C:/msys64/mingw64/bin/gcc.exe");
            candidates.add("C:/mingw64/bin/gcc.exe");
        }
        for (String candidate : candidates) {
            if (usable(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean usable(String command) {
        try {
            ProcessBuilder builder = new ProcessBuilder(command, "--version");
            builder.redirectErrorStream(true);
            Process process = builder.start();
            try (var in = process.getInputStream()) {
                in.readAllBytes();
            }
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Exception ignored) {
            return false;
        }
    }
}
