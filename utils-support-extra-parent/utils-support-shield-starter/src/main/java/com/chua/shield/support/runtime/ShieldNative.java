package com.chua.shield.support.runtime;

import com.chua.shield.support.ShieldException;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 原生方法运行时（JDK 22+ Foreign Function &amp; Memory）：从受保护 jar 的加密资源
 * {@code META-INF/shield/native/<id>.bin} 解密出 DLL/SO/DYLIB，加载并调用 C 导出符号
 * {@code shield_native_<id>}。
 *
 * <p>被本地化编译的方法在 class 里只剩调用桩，方法体完全不在 Java 字节码中（元空间 dump 也拿不到）。</p>
 */
public final class ShieldNative {

    private static final String PREFIX = "META-INF/shield/native/";
    private static final Linker LINKER = Linker.nativeLinker();
    private static final Arena ARENA = Arena.ofShared();
    private static final Map<String, MethodHandle> HANDLES = new ConcurrentHashMap<>();

    private ShieldNative() {
    }

    /**
     * 调用原生方法。
     *
     * @param id   VM/原生函数标识
     * @param desc 原 Java 方法描述符
     * @param args 参数（已装箱的 int/long 系列）
     */
    public static Object invoke(String id, String desc, Object[] args) throws Throwable {
        MethodHandle handle = HANDLES.get(id);
        if (handle == null) {
            synchronized (HANDLES) {
                handle = HANDLES.get(id);
                if (handle == null) {
                    handle = load(id, desc);
                    HANDLES.put(id, handle);
                }
            }
        }
        List<String> argDescs = argDescriptors(desc);
        Object[] converted = new Object[argDescs.size()];
        for (int i = 0; i < argDescs.size(); i++) {
            Object value = args == null ? null : args[i];
            if ("J".equals(argDescs.get(i))) {
                converted[i] = ((Number) value).longValue();
            } else {
                converted[i] = ((Number) value).intValue();
            }
        }
        return handle.invokeWithArguments(converted);
    }

    private static MethodHandle load(String id, String desc) {
        try {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            if (loader == null) {
                loader = ShieldNative.class.getClassLoader();
            }
            byte[] library;
            try (var in = loader.getResourceAsStream(PREFIX + id + ".bin")) {
                if (in == null) {
                    throw new ShieldException("原生方法库不存在：" + id);
                }
                library = in.readAllBytes();
            }
            Path file = Files.createTempFile("chua-shield-native-", librarySuffix());
            Files.write(file, library);
            file.toFile().deleteOnExit();
            SymbolLookup lookup = SymbolLookup.libraryLookup(file, ARENA);
            MemorySegment symbol = lookup.find("shield_native_" + id)
                    .orElseThrow(() -> new ShieldException("原生符号不存在：shield_native_" + id));
            List<MemoryLayout> layouts = new ArrayList<>();
            for (String arg : argDescriptors(desc)) {
                layouts.add(layout(arg));
            }
            String returnDesc = returnDesc(desc);
            FunctionDescriptor descriptor = "V".equals(returnDesc)
                    ? FunctionDescriptor.ofVoid(layouts.toArray(MemoryLayout[]::new))
                    : FunctionDescriptor.of(layout(returnDesc), layouts.toArray(MemoryLayout[]::new));
            return LINKER.downcallHandle(symbol, descriptor);
        } catch (IOException e) {
            throw new ShieldException("加载原生方法库失败：" + id, e);
        }
    }

    private static MemoryLayout layout(String desc) {
        return "J".equals(desc) ? ValueLayout.JAVA_LONG : ValueLayout.JAVA_INT;
    }

    private static String librarySuffix() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return ".dll";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return ".dylib";
        }
        return ".so";
    }

    private static List<String> argDescriptors(String desc) {
        List<String> result = new ArrayList<>();
        int i = 1;
        while (i < desc.length() && desc.charAt(i) != ')') {
            int start = i;
            while (desc.charAt(i) == '[') {
                i++;
            }
            if (desc.charAt(i) == 'L') {
                i = desc.indexOf(';', i) + 1;
            } else {
                i++;
            }
            result.add(desc.substring(start, i));
        }
        return result;
    }

    private static String returnDesc(String desc) {
        return desc.substring(desc.indexOf(')') + 1);
    }
}
