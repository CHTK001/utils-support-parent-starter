package com.chua.shield.support.spi.archive;

import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ArchiveSource;
import com.chua.shield.support.spi.ShieldEntry;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 各类框架归档的通用展平工具：把嵌套 jar、BOOT-INF/WEB-INF 类目录、META-INF/services 统一收敛成
 * 目标 jar 的根类路径布局。
 */
final class FlattenSupport {

    private FlattenSupport() {
    }

    /**
     * 展平选项。
     */
    record Options(boolean bootInf, boolean webInf, boolean libJars, boolean mergeServices,
                   boolean dropSpringBootLoader) {
        static Options plain() {
            return new Options(false, false, false, false, false);
        }

        static Options bootInfWithServices() {
            return new Options(true, false, false, true, true);
        }
    }

    static String manifestValue(ArchiveSource source, String... keys) {
        Manifest manifest = source.manifest();
        if (manifest == null) {
            return null;
        }
        Attributes attributes = manifest.getMainAttributes();
        for (String key : keys) {
            String value = attributes.getValue(key);
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * 展平为逻辑条目计划。
     *
     * @param realMain 由调用方决定的主类；为空时由运行时启动器接收主类参数
     */
    static ArchivePlan flatten(ArchiveSource source, String realMain, Options options) {
        Map<String, byte[]> flattened = new LinkedHashMap<>();
        Map<String, LinkedHashSet<String>> services = new LinkedHashMap<>();
        List<byte[]> nestedJars = new ArrayList<>();

        for (String name : source.entryNames()) {
            if (name.startsWith("META-INF/versions/")) {
                throw new ShieldException("不支持多版本（multi-release）条目：" + name);
            }
            if (isSignatureOrManifest(name)) {
                continue;
            }
            if (options.dropSpringBootLoader() && name.startsWith("org/springframework/boot/loader/")) {
                continue;
            }
            byte[] data = source.read(name);
            if (data == null) {
                continue;
            }
            if (options.bootInf() && name.startsWith("BOOT-INF/classes/")) {
                addFlattened(flattened, services, name.substring("BOOT-INF/classes/".length()),
                        data, options.mergeServices());
            } else if (options.bootInf() && name.startsWith("BOOT-INF/lib/") && name.endsWith(".jar")) {
                nestedJars.add(data);
            } else if (options.bootInf() && name.startsWith("BOOT-INF/")) {
                // BOOT-INF/lib 非 jar 资源等忽略
            } else if (options.webInf() && name.startsWith("WEB-INF/classes/")) {
                addFlattened(flattened, services, name.substring("WEB-INF/classes/".length()),
                        data, options.mergeServices());
            } else if (options.webInf() && name.startsWith("WEB-INF/lib/") && name.endsWith(".jar")) {
                nestedJars.add(data);
            } else if (options.webInf() && name.startsWith("WEB-INF/")) {
                // WEB-INF 其他条目（web.xml 等）不进入运行类路径
            } else if (options.libJars() && name.startsWith("lib/") && name.endsWith(".jar")) {
                nestedJars.add(data);
            } else if (options.mergeServices() && name.startsWith("META-INF/services/")) {
                collectService(services, name, data);
            } else {
                flattened.putIfAbsent(name, data);
            }
        }
        for (byte[] nested : nestedJars) {
            unpackNestedJar(nested, flattened, services, options.mergeServices());
        }
        if (options.mergeServices()) {
            services.forEach((name, lines) -> flattened.put(name,
                    (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8)));
        }
        List<ShieldEntry> entries = new ArrayList<>(flattened.size());
        flattened.forEach((name, data) -> entries.add(new ShieldEntry(name, data)));
        return new ArchivePlan(realMain == null ? "" : realMain, entries);
    }

    private static void addFlattened(Map<String, byte[]> flattened,
                                     Map<String, LinkedHashSet<String>> services,
                                     String target, byte[] data, boolean mergeServices) {
        if (mergeServices && target.startsWith("META-INF/services/")) {
            collectService(services, target, data);
        } else {
            flattened.putIfAbsent(target, data);
        }
    }

    private static void unpackNestedJar(byte[] jarBytes, Map<String, byte[]> target,
                                        Map<String, LinkedHashSet<String>> services, boolean mergeServices) {
        Set<String> seen = new HashSet<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(jarBytes))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!seen.add(name) || skipNested(name)) {
                    continue;
                }
                if (mergeServices && name.startsWith("META-INF/services/")) {
                    collectService(services, name, in.readAllBytes());
                    continue;
                }
                target.putIfAbsent(name, in.readAllBytes());
            }
        } catch (IOException e) {
            throw new ShieldException("展开嵌套 jar 失败", e);
        }
    }

    private static boolean skipNested(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        if (upper.equals("META-INF/MANIFEST.MF") || upper.startsWith("META-INF/SHIELD/")) {
            return true;
        }
        if (upper.startsWith("META-INF/VERSIONS/") || upper.equals("MODULE-INFO.CLASS")) {
            return true;
        }
        return upper.endsWith(".SF") || upper.endsWith(".RSA")
                || upper.endsWith(".DSA") || upper.endsWith(".EC");
    }

    private static void collectService(Map<String, LinkedHashSet<String>> services, String name, byte[] data) {
        LinkedHashSet<String> lines = services.computeIfAbsent(name, key -> new LinkedHashSet<>());
        for (String line : new String(data, StandardCharsets.UTF_8).split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                lines.add(trimmed);
            }
        }
    }

    static boolean isSignatureOrManifest(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        if (upper.equals("META-INF/MANIFEST.MF") || upper.startsWith("META-INF/SHIELD/")) {
            return true;
        }
        if (!upper.startsWith("META-INF/")) {
            return false;
        }
        return upper.endsWith(".SF") || upper.endsWith(".RSA")
                || upper.endsWith(".DSA") || upper.endsWith(".EC");
    }
}
