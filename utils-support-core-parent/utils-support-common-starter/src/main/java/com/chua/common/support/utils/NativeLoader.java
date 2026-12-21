package com.chua.common.support.utils;

import com.chua.common.support.collection.wrap.Wraps;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import com.chua.common.support.utils.StringUtils;

/**
 * 支持链式、任务标识、MD5校验、固定目录的原生库加载器。
 * <p>
 * 从 类路径:/NAT/{platformdir}/ 抽取原生库到目标目录。
 * 默认抽取后 系统.加载；可通过 {@link #extractOnly(boolean)} 仅抽取（如 faceengine 自行加载）。
 * </p>
 * <p>
 * 也支持通过 {@link #basePath(String)} 指定任意 类路径 路径，
 * 用于抽取模型目录等非原生库资源（如 模型/minimind/ 下的 模型.onnx + tokenizer.json）。
 * </p>
 * <p>
 * 用法：
 * <pre>
 * // 抽取并加载原生库
 * NativeLoader.of("rust-module")
 *     .toTarget(modelPath + "/rust")
 *     .glob("libxxx*")
 *     .load();
 *
 * // 仅抽取原生库（ArcSoft FaceEngine 等）
 * NativeLoader.of("arcsoft")
 *     .toTarget(modelPath + "/arcsoft")
 *     .glob("libarcsoft_face*.dll")
 *     .extractOnly(true)
 *     .load();
 *
 * // 抽取模型目录资源（tokenizer.json 等附加文件）
 * NativeLoader.of("minimind-resources")
 *     .basePath("models/minimind/")
 *     .toTarget(modelRoot)
 *     .glob("*")
 *     .extractOnly(true)
 *     .load();
 * </pre>
 * </p>
 *
 * @author CH
 * @since 4.0.0.42
 */
public class NativeLoader {

    /**
     * 加载
     */
    private static final Map<String, Boolean> LOADED = new ConcurrentHashMap<>();

    /** 按加载 key 细粒度加锁；不同库、不同目标目录可以并行加载。 */
    private static final Map<String, Object> LOAD_LOCKS = new ConcurrentHashMap<>();

    /** classpath 资源清单缓存；应用级 classloader 数量有限时复用枚举结果。 */
    private static final Map<ResourceCacheKey, ResourceManifest> RESOURCE_CACHE = new ConcurrentHashMap<>();

    /**
     * 任务标识
     */
    private final String taskId;
    /**
     * Classloader
     */
    private ClassLoader classLoader;
    /**
     * 目标目录
     */
    private Path targetDir;
    /**
     * Glob
     */
    private String glob;
    /**
     * MD5
     */
    private boolean md5;
    /**
     * Extractonly
     */
    private boolean extractOnly;
    /**
     * 是否启用全局 任务id 缓存（默认 true；同一 JVM 内同 任务id 只提取一次）
     */
    private boolean useCache;
    /**
     * 自定义 类路径 基础路径，覆盖默认的 NAT/{platformdir}/。
     * 设置后从指定路径抽取任意资源文件（如模型目录 模型/minimind/）。
     */
    private String basePath;

    /**
     * 创建 NAT加载 实例
     * @param taskId 任务标识
     */
    private NativeLoader(String taskId) {
        this.taskId = taskId;
        this.classLoader = Thread.currentThread().getContextClassLoader();
        this.glob = "*.dll";
        this.md5 = true;
        this.extractOnly = false;
        this.useCache = true;
    }

    /**
     * 创建加载器
     * @param taskId 任务标识
     * @return 的的结果
     */
    public static NativeLoader of(String taskId) {
        return new NativeLoader(taskId);
    }

    /**
     * 设置加载源 classloader，默认当前线程上下文 classloader
     * @param classLoader 类加载
     * @return 从的结果
     */
    public NativeLoader from(ClassLoader classLoader) {
        this.classLoader = classLoader != null ? classLoader : this.classLoader;
        return this;
    }

    /**
     * 设置目标目录（必填）。所有匹配的原生库将拷贝到该目录。
     * @param targetDir Targetdir
     * @return 转为Target的结果
     */
    public NativeLoader toTarget(String targetDir) {
        this.targetDir = Path.of(targetDir);
        return this;
    }

    /**
     * 设置目标目录（必填）。
     * @param targetDir Targetdir
     * @return 转为Target的结果
     */
    public NativeLoader toTarget(Path targetDir) {
        this.targetDir = targetDir;
        return this;
    }

    /**
     * 设置加载通配符，如 libarcsoft_face*.dll，默认 *.dll
     * @param glob glob
     * @return glob的结果
     */
    public NativeLoader glob(String glob) {
        this.glob = glob;
        return this;
    }

    /**
     * 是否启用 MD5 校验（默认 true）。启用时只有内容变化才重新拷贝。
     * @param md5 md5
     * @return withMd5的结果
     */
    public NativeLoader withMd5(boolean md5) {
        this.md5 = md5;
        return this;
    }

    /**
     * 仅抽取到目标目录，不调用 系统.加载。
     * faceengine 等 SDK 自行加载 DLL 时使用。
     * @param extractOnly extractonly
     * @return extractOnly的结果
     */
    public NativeLoader extractOnly(boolean extractOnly) {
        this.extractOnly = extractOnly;
        return this;
    }

    /**
     * 是否启用全局 任务id 缓存。
     * <p>
     * 默认 {@code true}：同一 JVM 内同 任务id 只会提取一次，后续调用直接跳过。
     * 若每次调用都使用新的空目标目录（如按临时目录加载模型），应设为 {@code false}，
     * 保证每次执行都重新提取资源。
     * </p>
     *
     * @param useCache {@code true} 启用缓存（默认）；{@code false} 每次执行都重新提取
     * @return this
     */
    public NativeLoader cacheable(boolean useCache) {
        this.useCache = useCache;
        return this;
    }

    /**
     * 设置自定义 类路径 基础路径，覆盖默认的 NAT/{platformdir}/。
     * <p>
     * 默认从 类路径:/NAT/{platformdir}/ 抽取原生库；
     * 设置后从指定路径抽取任意资源文件，适用于模型目录等非原生库场景。
     * </p>
     *
     * @param basePath 类路径 路径，如 "模型/minimind/"
     * @return this
     */
    public NativeLoader basePath(String basePath) {
        this.basePath = basePath;
        return this;
    }

    /**
     * 执行：按 glob 匹配 类路径:/NAT/{platformdir}/ 下的资源，
     * 拷贝到 Targetdir；非 extractonly 时再按文件名排序 系统.加载。
     * <p>
     * 同一 任务id 只会执行一次，后续直接返回。
     */
    public void load() {
        if (targetDir == null) {
            throw new IllegalStateException("targetDir 未设置，请先调用 toTarget()");
        }
        String resourceBase = basePath != null
                ? basePath
                : ("native/" + NativeUtils.getPlatformDir() + "/");
        ClassLoader effectiveClassLoader = effectiveClassLoader();
        ResourceManifest manifest = resourceManifest(effectiveClassLoader, resourceBase, glob);
        String loadKey = loadKey(effectiveClassLoader, resourceBase, manifest.fingerprint());
        Object lock = LOAD_LOCKS.computeIfAbsent(loadKey, ignored -> new Object());
        synchronized (lock) {
            boolean alreadyLoaded = useCache && LOADED.containsKey(loadKey);
            if (alreadyLoaded && targetFilesPresent(manifest)) {
                return;
            }
            doLoad(manifest, loadKey, !alreadyLoaded);
            if (useCache) {
                LOADED.put(loadKey, Boolean.TRUE);
            }
        }
    }


    /**
     * 执行加载
     */
    private void doLoad(ResourceManifest manifest, String loadKey, boolean loadLibraries) {
        if (targetDir == null) {
            throw new IllegalStateException("targetDir 未设置，请先调用 toTarget()");
        }
        try {
            Files.createDirectories(targetDir);
            List<ResourceItem> matched = manifest.items();
            if (matched.isEmpty()) {
                throw new UnsatisfiedLinkError("未在 classpath 找到匹配 " + glob + " 的文件: " + basePath);
            }

            Path stagingDir = stagingDir(loadKey, manifest.fingerprint());
            stageResources(matched, stagingDir, manifest.fingerprint(), md5);
            for (ResourceItem item : matched) {
                Path staged = stagingDir.resolve(item.name);
                Path target = targetDir.resolve(item.name);
                Files.copy(staged, target, StandardCopyOption.REPLACE_EXISTING);
            }

            if (!extractOnly && loadLibraries) {
                Set<String> loadedNames = Wraps.linkedSet();
                for (ResourceItem item : matched) {
                    if (loadedNames.add(item.name)) {
                        NativeUtils.loadFromPathInternal(null, stagingDir.resolve(item.name).toString());
                    }
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("NativeLoader 加载失败: taskId=" + taskId, e);
        }
    }

    /**
     * 检查本次精确匹配的文件是否都已落在目标目录。
     *
     * @param manifest 本次资源清单
     * @return true 表示缓存结果仍可直接使用
     */
    private boolean targetFilesPresent(ResourceManifest manifest) {
        for (ResourceItem item : manifest.items()) {
            if (!Files.isRegularFile(targetDir.resolve(item.name))) {
                return false;
            }
        }
        return !manifest.items().isEmpty();
    }

    /**
     * 取得当前有效类加载器。
     *
     * @return 当前类加载器
     */
    private ClassLoader effectiveClassLoader() {
        return classLoader != null ? classLoader : NativeLoader.class.getClassLoader();
    }

    /**
     * 按资源内容、加载参数和目标目录生成加载 key。
     *
     * @param loader 类加载器
     * @param resourceBase 资源根路径
     * @param fingerprint 资源内容指纹
     * @return 加载 key
     */
    private String loadKey(ClassLoader loader, String resourceBase, String fingerprint) {
        return System.identityHashCode(loader) + "|" + taskId + "|" + resourceBase + "|" + glob
                + "|" + targetDir.toAbsolutePath().normalize() + "|" + extractOnly + "|" + md5 + "|" + fingerprint;
    }

    /**
     * 获取带缓存的资源清单。缓存只保存枚举结果，真正的内容指纹在首次建立清单时计算。
     *
     * @param loader 类加载器
     * @param resourceBase 资源根路径
     * @param resourceGlob 文件 glob
     * @return 资源清单
     */
    private ResourceManifest resourceManifest(ClassLoader loader, String resourceBase, String resourceGlob) {
        ResourceCacheKey key = new ResourceCacheKey(loader, resourceBase, resourceGlob);
        return RESOURCE_CACHE.computeIfAbsent(key, ignored -> {
            try {
                List<ResourceItem> items = listClasspathResources(loader, resourceBase, resourceGlob);
                return new ResourceManifest(items, computeResourcesFingerprint(items));
            } catch (Exception e) {
                throw new NativeLoadException("枚举 native 资源失败: " + resourceBase + "/" + resourceGlob, e);
            }
        });
    }

    /**
     * 把资源先写入按内容指纹隔离的目录。指纹目录天然避免不同版本/不同 jar 互相覆盖。
     *
     * @param items 精确匹配的资源
     * @param stagingDir staging 目录
     * @param fingerprint 内容指纹
     * @throws Exception 抽取失败
     */
    private static void stageResources(List<ResourceItem> items, Path stagingDir, String fingerprint,
                                       boolean verifyCache)
            throws Exception {
        Files.createDirectories(stagingDir);
        Path marker = stagingDir.resolve(".native-loader-" + fingerprint);
        boolean complete = verifyCache && Files.isRegularFile(marker);
        if (complete) {
            for (ResourceItem item : items) {
                if (!Files.isRegularFile(stagingDir.resolve(item.name))) {
                    complete = false;
                    break;
                }
            }
        }
        if (complete) {
            return;
        }
        for (ResourceItem item : items) {
            Path destination = stagingDir.resolve(item.name);
            if (verifyCache && Files.isRegularFile(destination)) {
                continue;
            }
            Path temp = destination.resolveSibling(destination.getFileName() + ".tmp");
            try (InputStream in = item.open()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.writeString(marker, fingerprint, StandardCharsets.US_ASCII);
    }

    /**
     * 资源 staging 目录。
     *
     * @param loadKey 加载 key
     * @param fingerprint 内容指纹
     * @return staging 目录
     */
    private Path stagingDir(String loadKey, String fingerprint) {
        String safeTask = taskId == null || taskId.isBlank()
                ? "anonymous" : taskId.replaceAll("[^A-Za-z0-9._-]", "_");
        String safeKey = Integer.toHexString(loadKey.hashCode());
        return NativeUtils.tempRoot().resolve(safeTask).resolve(safeKey).resolve(fingerprint);
    }

    /**
     * 列表类路径resources
     * @param resourceBase resourcebase
     * @return 列表类路径resources的结果
     * @throws Exception 异常
    */
    private List<ResourceItem> listClasspathResources(ClassLoader loader, String resourceBase,
                                                      String resourceGlob) throws Exception {
        List<ResourceItem> result = Wraps.list();
        // 原生镜像内不存在目录资源条目，getResources(目录) 无法枚举，直接走精确路径探测
        if (!isNativeImageRuntime()) {
            Enumeration<URL> urls = loader.getResources(resourceBase);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                String protocol = url.getProtocol();
                if ("file".equals(protocol)) {
                    java.io.File dirFile = new java.io.File(url.toURI());
                    java.io.File[] files = dirFile.listFiles((d, name) -> match(name, resourceGlob));
                    if (files != null) {
                        for (java.io.File f : files) {
                            result.add(new ResourceItem(f.getName(), f.length(),
                                    () -> Files.newInputStream(f.toPath())));
                        }
                    }
                } else if ("jar".equals(protocol)) {
                    JarURLConnection conn = (JarURLConnection) url.openConnection();
                    try (JarFile jarFile = conn.getJarFile()) {
                        Enumeration<JarEntry> entries = jarFile.entries();
                        while (entries.hasMoreElements()) {
                            JarEntry entry = entries.nextElement();
                            String name = entry.getName();
                            if (entry.isDirectory() || !name.startsWith(resourceBase)) {
                                continue;
                            }
                            String simpleName = name.substring(resourceBase.length());
                            if (simpleName.contains("/")) {
                                continue;
                            }
                            if (!match(simpleName, resourceGlob)) {
                                continue;
                            }
                            long size = entry.getSize();
                            result.add(new ResourceItem(simpleName, size < 0 ? 0 : size,
                                    () -> loader.getResourceAsStream(name)));
                        }
                    }
                } else {
 // other 协议 not 支持
                }
            }
        }
        if (result.isEmpty()) {
            probeClasspathResources(loader, resourceBase, resourceGlob, result);
        }
        return result;
    }

    /**
     * 是否运行在 graalvm NAT 镜像 可执行文件中。
     *
     * @return true 表示当前是原生镜像运行期
     */
    private static boolean isNativeImageRuntime() {
        try {
            String code = System.getProperty("org.graalvm.nativeimage.imagecode");
            return "runtime".equals(code) || "buildtime".equals(code);
        } catch (Throwable ignored) {
            // 属性不可用视为非原生镜像
        }
        return false;
    }

    /**
     * 原生镜像/目录枚举为空时的精确资源探测。
     * <p>原生镜像中目录无条目，无法用 {@code getResources(baseDir)} 枚举，
     * 因此由 glob 与 任务id 派生候选文件名，按平台目录用精确路径
     * {@code getResourceAsStream(fullPath)} 探测，命中的资源即可被
     * {@link #doLoad()} 抽取并加载。</p>
     *
     * @param resourceBase 默认 类路径 基础路径（如 NAT/窗口-x86_64/）
     * @param result       输出集合
     */
    private void probeClasspathResources(ClassLoader loader, String resourceBase, String resourceGlob,
                                         List<ResourceItem> result) {
        List<String> basePaths = Wraps.list();
        if (StringUtils.isNotEmpty(resourceBase)) {
            basePaths.add(resourceBase);
        }
        for (String dir : NativeUtils.getPlatformDirCandidates()) {
            basePaths.add("native/" + dir + "/");
        }
        basePaths.add("native/");

        for (String name : probeCandidateNames(resourceGlob)) {
            for (String base : basePaths) {
                String full = base + name;
                try (InputStream in = loader.getResourceAsStream(full)) {
                    if (in != null) {
                        String resolved = full;
                        result.add(new ResourceItem(name, -1, () -> loader.getResourceAsStream(resolved)));
                        return;
                    }
                } catch (Exception ignored) {
 // 继续 探针
                }
            }
        }
    }

    /**
     * 由 glob 与 任务id 派生候选文件名。
     *
     * @return 候选文件名列表
     */
    private List<String> probeCandidateNames(String resourceGlob) {
        Set<String> bases = Wraps.linkedSet();
        if (!resourceGlob.contains("*") && !resourceGlob.contains("?")) {
            bases.add(resourceGlob);
        }
        if (StringUtils.isNotEmpty(taskId)) {
            bases.add(taskId);
            bases.add(taskId.replace('-', '_'));
            bases.add(taskId.replace('_', '-'));
        }
        int star = resourceGlob.indexOf('*');
        int q = resourceGlob.indexOf('?');
        int cut = star < 0 ? (q < 0 ? -1 : q) : (q < 0 ? star : Math.min(star, q));
        if (cut > 0) {
            String prefix = resourceGlob.substring(0, cut);
            while (!prefix.isEmpty() && (prefix.endsWith(".") || prefix.endsWith("*") || prefix.endsWith("?"))) {
                prefix = prefix.substring(0, prefix.length() - 1);
            }
            if (!prefix.isEmpty()) {
                bases.add(prefix);
            }
        }
        List<String> names = Wraps.list();
        for (String b : bases) {
            names.add(NativeUtils.getLibraryFileName(b));
            names.add(NativeUtils.getLibraryFileName(b, false));
        }
        return names;
    }

    /**
     * 匹配
     *
     * @param name 名称
     * @param glob glob
     * @return 匹配的结果
     */
    private static boolean match(String name, String glob) {
        if (name == null) {
            return false;
        }
        String regex = glob.replace(".", "\\.")
                .replace("*", ".*")
                .replace("?", ".");
        return name.matches(regex);
    }

    /**
     * computeresourcesmd
     * @param items items
     * @return 资源真实内容指纹
     * @throws Exception 异常
    */
    private static String computeResourcesFingerprint(List<ResourceItem> items) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        List<ResourceItem> sorted = Wraps.list(items);
        sorted.sort((a, b) -> a.name.compareTo(b.name));
        for (ResourceItem item : sorted) {
            md.update(item.name.getBytes(StandardCharsets.UTF_8));
            try (InputStream in = item.open()) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    md.update(buffer, 0, read);
                }
            }
        }
        return bytesToHex(md.digest());
    }

    /**
     * bytes转为hex
     *
     * @param bytes bytes
     * @return bytes转为hex的结果
     * @author CH
     * @since 4.0.0
     */
    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /** 资源清单缓存 key。 */
    private record ResourceCacheKey(ClassLoader loader, String basePath, String glob) {
    }

    /** 已枚举资源及真实内容指纹。 */
    private record ResourceManifest(List<ResourceItem> items, String fingerprint) {
        private ResourceManifest {
            items = List.copyOf(items);
        }
    }

    /** NativeLoader 内部异常，便于从 computeIfAbsent 中保留可读原因。 */
    private static final class NativeLoadException extends RuntimeException {
        private NativeLoadException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    @FunctionalInterface
    private interface StreamSupplier {
        InputStream open() throws Exception;
    }

    private static final class ResourceItem {
        /**
         * 名称
         */
        private final String name;
        /**
         * 尺寸
         */
        private final long size;
        /**
         * 供应商
         */
        private final StreamSupplier supplier;

        /**
         * 创建 resourceitem 实例
         * @param name 名称
         * @param size long
         * @param supplier 流供应商
         * @return ResourceItem的结果
         */
        private ResourceItem(String name, long size, StreamSupplier supplier) {
            this.name = name;
            this.size = size;
            this.supplier = supplier;
        }

        /**
         * 打开
         * @return 打开的结果
         * @throws Exception 异常
        */
        private InputStream open() throws Exception {
            InputStream in = supplier.open();
            if (in == null) {
                throw new UnsatisfiedLinkError("无法打开资源: " + name);
            }
            return in;
        }
    }
}
