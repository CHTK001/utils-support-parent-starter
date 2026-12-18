package com.chua.shield.support.spi.archive;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.shield.support.ShieldException;
import com.chua.shield.support.spi.ArchivePlan;
import com.chua.shield.support.spi.ShieldArchiveHandler;
import com.chua.shield.support.spi.ShieldEntry;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Spring Boot 可执行 fat jar 处理器。
 *
 * <p>Spring Boot 的类由 {@code LaunchedURLClassLoader} 从 {@code BOOT-INF/classes} 与嵌套
 * {@code BOOT-INF/lib/*.jar} 读取，不经过本模块的解密类加载器。因此本处理器把 fat jar
 * <b>展平</b>成普通可执行 jar 的类路径布局：{@code BOOT-INF/classes/**} 提到根，
 * {@code BOOT-INF/lib/*.jar} 解包到根，丢弃 Spring Boot loader 自身，真实主类取清单的
 * {@code Start-Class}。展平后再由统一流程逐类加密。</p>
 *
 * <p>展平的代价：同名类以 {@code BOOT-INF/classes} 优先；嵌套 jar 的 {@code META-INF/services}
 * 会被跳过（由宿主自行合并）；多版本条目 {@code META-INF/versions/**} 不支持。</p>
 */
@Spi(value = "spring-boot", order = 100)
public final class SpringBootArchiveHandler implements ShieldArchiveHandler {

    private static final String CLASSES_PREFIX = "BOOT-INF/classes/";
    private static final String LIB_PREFIX = "BOOT-INF/lib/";
    private static final String LOADER_PREFIX = "org/springframework/boot/loader/";

    @Override
    public String name() {
        return "spring-boot";
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public boolean supports(Manifest manifest, Set<String> entryNames) {
        if (manifest != null && manifest.getMainAttributes().getValue("Start-Class") != null) {
            return true;
        }
        for (String name : entryNames) {
            if (name.startsWith(CLASSES_PREFIX) || name.startsWith(LIB_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ArchivePlan plan(ZipFile archive, Manifest manifest) {
        if (manifest == null) {
            throw new ShieldException("输入 jar 缺少 MANIFEST");
        }
        String realMain = manifest.getMainAttributes().getValue("Start-Class");
        if (realMain == null || realMain.isBlank()) {
            throw new ShieldException("Spring Boot jar 缺少 Start-Class，无法确定入口");
        }
        Map<String, byte[]> flattened = new LinkedHashMap<>();
        Map<String, java.util.LinkedHashSet<String>> services = new LinkedHashMap<>();
        List<byte[]> nestedJars = new ArrayList<>();
        Enumeration<? extends ZipEntry> iterator = archive.entries();
        while (iterator.hasMoreElements()) {
            ZipEntry entry = iterator.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) {
                continue;
            }
            if (name.startsWith("META-INF/versions/")) {
                throw new ShieldException("不支持多版本（multi-release）条目：" + name);
            }
            byte[] data = read(archive, entry);
            if (name.startsWith(CLASSES_PREFIX)) {
                String target = name.substring(CLASSES_PREFIX.length());
                if (target.startsWith("META-INF/services/")) {
                    collectService(services, target, data);
                } else {
                    flattened.putIfAbsent(target, data);
                }
            } else if (name.startsWith(LIB_PREFIX) && name.endsWith(".jar")) {
                nestedJars.add(data);
            } else if (name.startsWith("BOOT-INF/") || name.startsWith(LOADER_PREFIX)) {
                // BOOT-INF/lib 里的非 jar 资源与 Spring Boot loader 本身在展平后都不需要
                continue;
            } else if (name.startsWith("META-INF/services/")) {
                collectService(services, name, data);
            } else {
                flattened.putIfAbsent(name, data);
            }
        }
        for (byte[] nested : nestedJars) {
            unpackNestedJar(nested, flattened, services);
        }
        // 展平后合并所有嵌套 jar 与 BOOT-INF/classes 的 META-INF/services，ServiceLoader 才能发现全部实现
        services.forEach((name, lines) -> flattened.put(name,
                (String.join("\n", lines) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        List<ShieldEntry> entries = new ArrayList<>(flattened.size());
        flattened.forEach((name, data) -> entries.add(new ShieldEntry(name, data)));
        return new ArchivePlan(realMain, entries);
    }

    private static void collectService(Map<String, java.util.LinkedHashSet<String>> services,
                                       String name, byte[] data) {
        var lines = services.computeIfAbsent(name, key -> new java.util.LinkedHashSet<>());
        for (String line : new String(data, java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                lines.add(trimmed);
            }
        }
    }

    private void unpackNestedJar(byte[] jarBytes, Map<String, byte[]> target,
                                 Map<String, java.util.LinkedHashSet<String>> services) {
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
                if (name.startsWith("META-INF/services/")) {
                    collectService(services, name, in.readAllBytes());
                    continue;
                }
                target.putIfAbsent(name, in.readAllBytes());
            }
        } catch (IOException e) {
            throw new ShieldException("展开 BOOT-INF/lib 嵌套 jar 失败", e);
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

    private static byte[] read(ZipFile archive, ZipEntry entry) {
        try (InputStream in = archive.getInputStream(entry)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new ShieldException("读取输入 jar 条目失败：" + entry.getName(), e);
        }
    }

    /**
     * 供诊断：主类属性名。
     */
    public static String startClassAttribute() {
        return "Start-Class";
    }
}
