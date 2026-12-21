package com.chua.deeplearning.support.engine;

import ai.djl.translate.Translator;
import com.chua.common.support.collection.wrap.Wraps;
import com.chua.deeplearning.support.translator.ITranslator;
import com.chua.deeplearning.support.translator.TranslatorUnwrappable;
import com.chua.common.support.reflection.ReflectUtils;
import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import com.chua.common.support.utils.StringUtils;
import com.chua.common.support.utils.CollectionUtils;

/**
 * 模型注册表。
 * <p>子模块通过 {@link #register(String, String, Class, Class, Class, String)} 静态注册模型，
 * 主框架启动时扫描 SPI 触发注册；Translator 类在首次推理时懒加载。</p>
 * <p>模型路径解析顺序：绝对路径 → 模型根目录相对路径 → classpath/JAR 内嵌资源（必要时解压到临时目录）。</p>
 *
 * @since 4.0.0.42
 * @author CH
 */
@Slf4j
public final class ModelRegistry {

    /**
     * JVM 属性：临时目录
     */
    private static final String SYS_TMPDIR = "java.io.tmpdir";

    /**
     * 深度学习模型缓存目录名
     */
    private static final String CACHE_DIR_NAME = "chua-dl-models";

    /**
     * 默认模型根目录
     */
    private static final String DEFAULT_MODEL_ROOT_DIR = "models/onnx";

    /**
     * 系统属性：模型根目录
     */
    private static final String PROP_MODEL_ROOT_DIR = "deeplearning.model.root-dir";

    /**
     * 系统属性：模型下载缓存目录
     */
    private static final String PROP_MODEL_CACHE_DIR = "deeplearning.model.cache-dir";

    /**
     * REGISTRY
    */
    private static final Map<String, Entry> REGISTRY = new ConcurrentHashMap<>();

    /**
     * 外部模型目录 → 其模板模型标识 的反查表。
     *
     * <p>{@link #registerExternalDirectory} 以「目录绝对路径」为键写入 {@link #REGISTRY}，
     * 因此按模板模型标识（如 {@code bge-large-zh-embedding}）反查其外部目录时，
     * {@link #resolveModelPath(String)} 查不到——两者不是同一个键。这里单独记录
     * 「目录 → 模板」关系，供按模型标识定位服务器本地模型目录使用。</p>
     */
    private static final Map<String, String> EXTERNAL_TEMPLATE = new ConcurrentHashMap<>();
    /**
     * CLASSPATCACHE
    */
    private static final Map<String, Path> CLASSPATH_CACHE = new ConcurrentHashMap<>();
    /**
     * 模型根dir
    */
    private static volatile String modelRootDir = initModelRootDir();
    /**
     * extract根
    */
    private static volatile Path extractRoot = initExtractRoot();
    /**
     * downloader
    */
    private static volatile ModelDownloader downloader = new DefaultModelDownloader();

    /**
     * 类路径 资源前缀
     */
    private static final String CLASSPATH_PREFIX = "classpath:";

    /**
     * 类路径 模型资源子路径：onnx
     */
    private static final String CLASSPATH_MODEL_ONNX = "models/onnx/";

    /**
     * 类路径 模型资源子路径：pytorch
     */
    private static final String CLASSPATH_MODEL_PYTORCH = "models/pytorch/";

    /**
     * 类路径 模型资源子路径：飞桨
     */
    private static final String CLASSPATH_MODEL_PADDLE = "models/paddle/";

    /**
     * 类路径 模型资源子路径：tensorflow
     */
    private static final String CLASSPATH_MODEL_TENSORFLOW = "models/tensorflow/";

    /**
     * 类路径 模型资源子路径：safetensors
     */
    private static final String CLASSPATH_MODEL_SAFETENSORS = "models/safetensors/";

    /**
     * 类路径 模型资源子路径前缀
     */
    private static final String CLASSPATH_MODEL_PREFIX = "models/";

    /**
     * 模型文件后缀名列表
     */
    private static final String[] MODEL_SUFFIXES = {".onnx", ".pt", ".pth", ".pdmodel", ".pb", ".safetensors"};

    /**
     * 临时文件前缀
     */
    private static final String TEMP_FILE_PREFIX = "dl-";

    /**
     * 部分文件后缀
     */
    private static final String PART_SUFFIX = ".part";

    /**
     * 默认连接超时时间（毫秒）
     */
    private static final int DEFAULT_CONNECT_TIMEOUT = 15000;

    /**
     * 默认读取超时时间（毫秒）
     */
    private static final int DEFAULT_READ_TIMEOUT = 30000;

    /**
     * 默认 用户-Agent
     */
    private static final String DEFAULT_USER_AGENT = "Mozilla/5.0";

    /**
     * HTTP 位置 头
     */
    private static final String HEADER_LOCATION = "Location";

    /**
     * 解压缓冲区大小
     */
    private static final int UNZIP_BUFFER_SIZE = 8192;

    /**
     * 下载目录名
     */
    private static final String DOWNLOAD_DIR = "download";

    /**
     * ONNX 附加文件后缀
     */
    private static final String ONNX_EXTRA_FILE_SUFFIX = ".extra_file";

    /**
     * ONNX 外部权重后缀（多文件模型：模型.onnx + 模型.onnx_数据）
     */
    private static final String ONNX_DATA_SUFFIX = "_data";

    /**
     * Safetensors 索引文件后缀
     */
    private static final String SAFETENSORS_INDEX_SUFFIX = ".index.json";

    /**
     * 重定向 HTTP 状态码下限
     */
    private static final int HTTP_REDIRECT_MIN = 300;

    /**
     * 重定向 HTTP 状态码上限
     */
    private static final int HTTP_REDIRECT_MAX = 400;

    /**
     * 模型注册条目。
     *
     * @param modelId             模型标识
     * @param translatorClassName DJL Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对模型根目录 / 类路径 路径，可为 空
     * @param downloadUrl         远程下载地址，可用逗号/分号/竖线（含中文标点）或空白分隔配置
     *                            多个候选地址（按序容灾尝试），空表示不下载
     * @param downloadMirrors     主文件的备用镜像地址（主地址失败时依次尝试），可为 空
     * @param downloadFiles       随主文件一并下载的附属文件清单（绝对 URL，或相对
     *                            主文件同目录的路径），可为 空；与 {@code downloadMirrors}
     *                            （同文件多地址容灾）语义独立
     * @param compress            下载文件是否为压缩包
     * @param downloadFileName    压缩包内目标文件名（compress=true 时生效）
     * @param hardwareConfig      硬件配置（设备/显存上限/推荐标记），可为 空
     */
    public record Entry(String modelId, String translatorClassName,
                        Class<?> inputType, Class<?> outputType,
                        Class<?> capabilityInterface, String relativePath,
                        String downloadUrl, List<String> downloadMirrors,
                        List<String> downloadFiles,
                        boolean compress, String downloadFileName,
                        com.chua.deeplearning.support.model.HardwareConfig hardwareConfig) {

        /**
         * 规范构造器：对镜像地址与附属文件清单做防御性拷贝。
         *
         * <p>value class 前置条件——集合组件必须深不可变。此处保留 {@code null} 语义
         * （{@code registerExternalDirectory} 与无镜像的注册入口均显式传 {@code null}），
         * 且元素可能为 {@code null}（下载侧对空元素显式跳过），故采用可空安全的不可变包装
         * 而非 {@link List#copyOf}。</p>
         *
         * @param downloadMirrors 主文件备用镜像地址列表，可为 {@code null}
         * @param downloadFiles   附属文件清单，可为 {@code null}
         */
        public Entry {
            downloadMirrors = downloadMirrors == null ? null
                    : Collections.unmodifiableList(Wraps.list(downloadMirrors));
            downloadFiles = downloadFiles == null ? null
                    : Collections.unmodifiableList(Wraps.list(downloadFiles));
        }

        /**
         * 是否作为对应能力类型的推荐模型（便捷方法）。
         *
         * @return true 表示推荐
         */
        public boolean isRecommended() {
            return hardwareConfig != null && hardwareConfig.recommended();
        }
    }

    /**
     * 注册表中是否已存在该模型键。
     *
     * @param modelId 模型标识
     * @return true 表示已注册
     */
    public static boolean isRegistered(String modelId) {
        return modelId != null && REGISTRY.containsKey(modelId);
    }

    /**
     * 判断给定值是否为已存在的服务器目录（绝对路径）。仅绝对路径才视为外部目录，
     * 避免把普通 modelId 误判。
     *
     * @param value 配置值
     * @return true 表示该值指向一个已存在的服务器目录
     */
    public static boolean isExistingDirectory(String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        // 非文件系统路径（如「提供者id:模型名」复合键）在 Windows 下解析会抛 InvalidPathException；
        // 这类值显然不是目录，安全返回 false，避免向上传播为 400。
        Path p;
        try {
            p = Paths.get(value.trim());
        } catch (InvalidPathException e) {
            return false;
        }
        return p.isAbsolute() && Files.isDirectory(p);
    }

    /**
     * 注册一个外部服务器目录模型：复用模板模型（同字段默认 / 同族模型）的 Translator、
     * 输入输出类型与能力接口，仅把模型键与解析路径覆盖为该目录。供 ONNX「服务器目录」选择使用。
     *
     * <p>目录内模型结构需与模板模型同族（相同 Translator 可解析）。</p>
     *
     * @param dirPath         服务器模型目录绝对路径
     * @param templateModelId 模板模型标识
     * @return 注册后的模型键（即目录路径）；模板缺失时原样返回
     */
    public static String registerExternalDirectory(String dirPath, String templateModelId) {
        if (StringUtils.isBlank(dirPath)) {
            return dirPath;
        }
        String key = dirPath.trim();
        if (REGISTRY.containsKey(key)) {
            return key;
        }
        Entry template = templateModelId == null ? null : REGISTRY.get(templateModelId);
        if (template == null) {
            log.warn("[deeplearning-engine] 外部目录模板模型未注册: {} (template={})", key, templateModelId);
            return key;
        }
        Entry external = new Entry(
                key,
                template.translatorClassName(),
                template.inputType(),
                template.outputType(),
                template.capabilityInterface(),
                key,
                null,
                null,
                null,
                false,
                null,
                template.hardwareConfig());
        REGISTRY.put(key, external);
        EXTERNAL_TEMPLATE.put(key, templateModelId);
        log.info("[deeplearning-engine] 已注册外部目录模型: {} (template={})", key, templateModelId);
        return key;
    }

    /**
     * 按模板模型标识查找为其注册的外部模型目录。
     *
     * <p>用于「服务器本地已放好模型、但 jar 内未打包」的部署形态：
     * {@link #resolveModelPath(String)} 只认模板自身登记的 classpath / 下载缓存路径，
     * 不会去看 {@link #registerExternalDirectory} 注册的目录。</p>
     *
     * @param templateModelId 模板模型标识，如 {@code bge-large-zh-embedding}
     * @return 已注册且目录真实存在的外部模型目录；无匹配时返回 {@code null}
     */
    public static Path findExternalDirectory(String templateModelId) {
        if (StringUtils.isBlank(templateModelId)) {
            return null;
        }
        String want = templateModelId.trim();
        for (Map.Entry<String, String> mapped : EXTERNAL_TEMPLATE.entrySet()) {
            if (want.equals(mapped.getValue())) {
                try {
                    Path dir = Paths.get(mapped.getKey());
                    if (Files.isDirectory(dir)) {
                        return dir;
                    }
                } catch (Exception ignore) {
                    // 非法路径，跳过
                }
            }
        }
        return null;
    }

    /**
     * 注销一个外部目录模型（仅移除键为绝对路径、且相对路径指向该目录的外部注册项，
     * 内置模型不受影响）。
     *
     * @param key 外部模型键（服务器目录绝对路径）
     * @return true 表示已移除
     */
    public static boolean unregisterExternal(String key) {
        if (StringUtils.isBlank(key)) {
            return false;
        }
        String k = key.trim();
        Entry e = REGISTRY.get(k);
        if (e != null && k.equals(e.relativePath()) && Paths.get(k).isAbsolute()) {
            EXTERNAL_TEMPLATE.remove(k);
            return REGISTRY.remove(k, e);
        }
        return false;
    }

    /**
     * 按类名注册模型（推荐，避免注册期加载 Translator）。
     *
     * @param modelId             模型标识
     * @param translatorClassName Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径或 类路径 路径
     */
    public static void register(String modelId, String translatorClassName,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath) {
        REGISTRY.put(modelId,
                     new Entry(modelId, translatorClassName, inputType, outputType, capabilityInterface, relativePath,
                               null, null, null, false, null, null));
        log.debug("[deeplearning-engine] ModelRegistry register: {} -> {}", modelId, translatorClassName);
    }

    /**
     * 按类名注册模型（含远程下载信息）。
     *
     * @param modelId             模型标识
     * @param translatorClassName Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径或 类路径 路径
     * @param downloadUrl         远程下载地址，可用逗号/分号/竖线（含中文标点）或空白分隔配置多个候选地址（按序容灾尝试）
     * @param compress            是否压缩包
     * @param downloadFileName    压缩包内目标文件名
     */
    public static void register(String modelId, String translatorClassName,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath,
                                String downloadUrl, boolean compress, String downloadFileName) {
        register(modelId, translatorClassName, inputType, outputType, capabilityInterface, relativePath,
                downloadUrl, null, compress, downloadFileName);
    }

    /**
     * 按类名注册模型（含远程下载信息与备用镜像地址）。
     *
     * @param modelId             模型标识
     * @param translatorClassName Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径或 类路径 路径
     * @param downloadUrl         远程下载地址，可用逗号/分号/竖线（含中文标点）或空白分隔配置多个候选地址（按序容灾尝试）
     * @param downloadMirrors     备用下载地址列表（主地址失败时依次尝试），可为 空
     * @param compress            是否压缩包
     * @param downloadFileName    压缩包内目标文件名
     */
    public static void register(String modelId, String translatorClassName,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath,
                                String downloadUrl, List<String> downloadMirrors,
                                boolean compress, String downloadFileName) {
        register(modelId, translatorClassName, inputType, outputType, capabilityInterface, relativePath,
                downloadUrl, downloadMirrors, compress, downloadFileName, null);
    }

    /**
     * 按类名注册模型（含远程下载信息与备用镜像地址、硬件配置）。
     *
     * @param modelId             模型标识
     * @param translatorClassName Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径或 类路径 路径
     * @param downloadUrl         远程下载地址，可用逗号/分号/竖线（含中文标点）或空白分隔配置多个候选地址（按序容灾尝试）
     * @param downloadMirrors     主文件备用镜像地址列表（主地址失败时依次尝试），可为 空
     * @param compress            是否压缩包
     * @param downloadFileName    压缩包内目标文件名
     * @param hardwareConfig      硬件配置（设备/显存上限/推荐标记），可为 空
     */
    public static void register(String modelId, String translatorClassName,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath,
                                String downloadUrl, List<String> downloadMirrors,
                                boolean compress, String downloadFileName,
                                com.chua.deeplearning.support.model.HardwareConfig hardwareConfig) {
        register(modelId, translatorClassName, inputType, outputType, capabilityInterface, relativePath,
                downloadUrl, downloadMirrors, null, compress, downloadFileName, hardwareConfig);
    }

    /**
     * 按类名注册模型（含远程下载信息、备用镜像地址与附属文件清单）。
     *
     * <p>{@code downloadFiles} 为随主文件一并下载的附属文件（如词表、配置）：
     * 绝对 URL 原样下载，相对路径按主文件实际下载地址的同目录拼接；
     * 与 {@code downloadMirrors} 的「同文件多地址容灾」语义互不混淆。</p>
     *
     * @param modelId             模型标识
     * @param translatorClassName Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径或 类路径 路径
     * @param downloadUrl         远程下载地址，可用逗号/分号/竖线（含中文标点）或空白分隔配置多个候选地址（按序容灾尝试）
     * @param downloadMirrors     主文件备用镜像地址列表（主地址失败时依次尝试），可为 空
     * @param downloadFiles       附属文件清单（绝对 URL 或相对主文件同目录路径），可为 空
     * @param compress            是否压缩包
     * @param downloadFileName    压缩包内目标文件名
     */
    public static void register(String modelId, String translatorClassName,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath,
                                String downloadUrl, List<String> downloadMirrors,
                                List<String> downloadFiles,
                                boolean compress, String downloadFileName) {
        register(modelId, translatorClassName, inputType, outputType, capabilityInterface, relativePath,
                downloadUrl, downloadMirrors, downloadFiles, compress, downloadFileName, null);
    }

    /**
     * 按类名注册模型（含远程下载信息、备用镜像地址、附属文件清单与硬件配置）——规范入口。
     *
     * @param modelId             模型标识
     * @param translatorClassName Translator 全限定类名
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径或 类路径 路径
     * @param downloadUrl         远程下载地址，可用逗号/分号/竖线（含中文标点）或空白分隔配置多个候选地址（按序容灾尝试）
     * @param downloadMirrors     主文件备用镜像地址列表（主地址失败时依次尝试），可为 空
     * @param downloadFiles       附属文件清单（绝对 URL 或相对主文件同目录路径），可为 空
     * @param compress            是否压缩包
     * @param downloadFileName    压缩包内目标文件名
     * @param hardwareConfig      硬件配置（设备/显存上限/推荐标记），可为 空
     */
    public static void register(String modelId, String translatorClassName,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath,
                                String downloadUrl, List<String> downloadMirrors,
                                List<String> downloadFiles,
                                boolean compress, String downloadFileName,
                                com.chua.deeplearning.support.model.HardwareConfig hardwareConfig) {
        List<String> mirrors = resolveMirrors(downloadUrl, downloadMirrors);
        REGISTRY.put(modelId, new Entry(modelId, translatorClassName, inputType, outputType, capabilityInterface,
                relativePath, downloadUrl, mirrors, downloadFiles, compress, downloadFileName, hardwareConfig));
        log.debug("[deeplearning-engine] ModelRegistry register: {} -> {} (downloadUrl={}, mirrors={}, files={})",
                modelId, translatorClassName, downloadUrl, mirrors, downloadFiles);
    }

    /**
     * 解析备用镜像地址列表。
     *
     * <p>downloadUrl 的候选地址（支持分隔符配置多个）中，凡 huggingface.co 地址且未显式提供
     * hf-mirror.com 镜像时，自动追加对应的 hf-mirror.com 备用镜像（国内可直接访问），
     * 保证下载失败时可自动切换。</p>
     *
     * @param downloadUrl     主下载地址（可为分隔符分隔的多个候选地址）
     * @param downloadMirrors 显式备用地址，可为 空
     * @return 镜像地址列表，可为 空
     */
    private static List<String> resolveMirrors(String downloadUrl, List<String> downloadMirrors) {
        List<String> mirrors = downloadMirrors == null ? Wraps.list() : Wraps.list(downloadMirrors);
        for (String url : splitDownloadUrls(downloadUrl)) {
            if (url.contains("huggingface.co") &&
                    mirrors.stream().noneMatch(m -> m != null && m.contains("hf-mirror.com"))) {
                mirrors.add(url.replace("huggingface.co", "hf-mirror.com"));
            }
        }
        return mirrors.isEmpty() ? null : List.copyOf(mirrors);
    }

    /**
     * 解析 downloadUrl 中的多个候选下载地址。
     *
     * <p>多个地址可用逗号、分号、竖线（含中文标点）或空白分隔，按配置顺序返回
     * （去重、去空）；单地址返回单元素列表。</p>
     *
     * @param downloadUrl 下载地址配置，可为 空
     * @return 候选地址列表（可能为空列表，不会为 空）
     */
    private static List<String> splitDownloadUrls(String downloadUrl) {
        List<String> urls = Wraps.list();
        if (downloadUrl == null || downloadUrl.isBlank()) {
            return urls;
        }
        for (String part : downloadUrl.split("[,，;；|\\s]+")) {
            String url = part.trim();
            if (!url.isEmpty() && !urls.contains(url)) {
                urls.add(url);
            }
        }
        return urls;
    }

    /**
     * 取 downloadUrl 的第一个候选地址（缓存文件名与附属文件相对路径的拼接基准）。
     *
     * @param entry 注册条目
     * @return 第一个候选地址，无法解析返回 空
     */
    private static String firstDownloadUrl(Entry entry) {
        List<String> urls = splitDownloadUrls(entry.downloadUrl());
        return urls.isEmpty() ? null : urls.getFirst();
    }

    /**
     * 解析下载文件名：显式 downloadFileName 优先，否则取第一个候选地址的最后一段。
     *
     * @param entry 注册条目
     * @return 下载文件名，无法解析返回 空
     */
    private static String resolveDownloadFileName(Entry entry) {
        if (entry.downloadFileName() != null && !entry.downloadFileName().isBlank()) {
            return entry.downloadFileName();
        }
        List<String> urls = splitDownloadUrls(entry.downloadUrl());
        return urls.isEmpty() ? null : lastSegment(urls.getFirst());
    }

    /**
     * 按 类 注册模型。
     *
     * @param modelId             模型标识
     * @param translatorClass     Translator 类
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     * @param relativePath        相对路径
     */
    public static void register(String modelId, Class<?> translatorClass,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface, String relativePath) {
        register(modelId, translatorClass.getName(), inputType, outputType, capabilityInterface, relativePath);
    }

    /**
     * 按 类 注册模型（无相对路径）。
     *
     * @param modelId             模型标识
     * @param translatorClass     Translator 类
     * @param inputType           输入类型
     * @param outputType          输出类型
     * @param capabilityInterface 能力接口
     */
    public static void register(String modelId, Class<?> translatorClass,
                                Class<?> inputType, Class<?> outputType,
                                Class<?> capabilityInterface) {
        register(modelId, translatorClass.getName(), inputType, outputType, capabilityInterface, null);
    }

    /**
     * 按模型标识查询。
     *
     * @param modelId 模型标识
     * @return 注册条目
     */
    public static Entry get(String modelId) {
        return REGISTRY.get(modelId);
    }

    /**
     * 获取全部注册项。
     *
     * @return 只读集合
     */
    public static Collection<Entry> getAll() {
        return Collections.unmodifiableCollection(REGISTRY.values());
    }

    /**
     * 按能力接口查询全部已注册模型。
     *
     * <p>capabilityInterface 为模型注册时声明的能力接口（如 {@code ImageDetector.class}、
     * {@code FeatureExtractor.class}、{@code ImageClassifier.class} 等），
     * 据此可精确枚举"具备某能力的所有模型"，供统一能力清单与前端展示使用。</p>
     *
     * @param capabilityInterface 能力接口（可为 空，返回全部）
     * @return 匹配的注册条目列表
     */
    public static List<Entry> getAllByCapability(Class<?> capabilityInterface) {
        if (capabilityInterface == null) {
            return Wraps.list(REGISTRY.values());
        }
        return REGISTRY.values().stream()
                .filter(e -> e.capabilityInterface() != null)
                .filter(e -> capabilityInterface.equals(e.capabilityInterface())
                        || capabilityInterface.isAssignableFrom(e.capabilityInterface()))
                .collect(java.util.stream.Collectors.toList());
    }

    /**
     * 按能力接口查询全部已注册模型 标识。
     *
     * @param capabilityInterface 能力接口
     * @return 模型 标识 列表
     */
    public static List<String> getModelIdsByCapability(Class<?> capabilityInterface) {
        return getAllByCapability(capabilityInterface).stream()
                .map(Entry::modelId)
                .collect(java.util.stream.Collectors.toList());
    }

    /**
     * 判断指定能力接口下是否已注册模型。
     *
     * @param capabilityInterface 能力接口
     * @return true 表示存在
     */
    public static boolean hasCapability(Class<?> capabilityInterface) {
        return !getAllByCapability(capabilityInterface).isEmpty();
    }

    /**
     * 初始化模型根目录：优先读系统属性 {@code deeplearning.model.root-dir}，
     * 未配置时使用默认 {@code models/onnx}（相对当前工作目录）。
     *
     * @return 模型根目录
     */
    private static String initModelRootDir() {
        String prop = System.getProperty(PROP_MODEL_ROOT_DIR);
        return (StringUtils.isNotBlank(prop)) ? prop.trim() : DEFAULT_MODEL_ROOT_DIR;
    }

    /**
     * 初始化模型下载缓存目录：优先读系统属性 {@code deeplearning.model.cache-dir}，
     * 未配置时使用 {@code %TEMP%/chua-dl-models}。
     *
     * @return 缓存目录
     */
    private static Path initExtractRoot() {
        String prop = System.getProperty(PROP_MODEL_CACHE_DIR);
        if (StringUtils.isNotBlank(prop)) {
            return Paths.get(prop.trim());
        }
        return Paths.get(System.getProperty(SYS_TMPDIR), CACHE_DIR_NAME);
    }

    /**
     * 设置模型根目录（文件系统）。
     *
     * @param dir 根目录
     */
    public static void setModelRootDir(String dir) {
        modelRootDir = dir;
    }

    /**
     * 获取模型根目录。
     *
     * @return 根目录
     */
    public static String getModelRootDir() {
        return modelRootDir;
    }

    /**
     * 设置 类路径 模型解压缓存目录。
     *
     * @param dir 缓存目录
     */
    public static void setExtractRoot(Path dir) {
        extractRoot = dir;
    }

    /**
     * 解析模型路径。
     * <ol>
     *   <li>相对路径 / 绝对路径（文件系统）</li>
     *   <li>classpath: 前缀或 classpath 资源（含 JAR 内嵌，自动解压到临时目录）</li>
     *   <li>{modelRoot}/{modelId}.{ext}</li>
     *   <li>递归扫描 modelRoot</li>
     *   <li>为该模型注册的外部目录（{@link #registerExternalDirectory}）</li>
     *   <li>Entry 中配置 downloadUrl 时，自动下载到缓存目录（compress=true 时解压 zip）</li>
     * </ol>
     *
     * @param modelId 模型标识
     * @return 本地可读 路径（类路径 资源会解压到缓存）
     */
    public static Path resolveModelPath(String modelId) {
        Entry entry = REGISTRY.get(modelId);
        Path root = Paths.get(modelRootDir);

        if (entry != null && entry.relativePath() != null && !entry.relativePath().isBlank()) {
            Path resolved = resolveConfiguredPath(entry.relativePath());
            if (resolved != null) {
                return resolved;
            }
        }

        // 带 downloadUrl 的多文件/非标准扩展名模型：优先命中下载缓存目录（download/<modelId>/<file>），
 // 避免在所有本地 降级 失败后仍尝试联网下载。
        if (entry != null && entry.downloadUrl() != null && !entry.downloadUrl().isBlank()) {
            Path dlTarget = cachedDownloadTarget(modelId, entry);
            if (dlTarget != null) {
                // 缓存命中时补齐 downloadFiles 声明的缺失附属文件（已存在则幂等跳过）
                downloadDeclaredFiles(modelId, entry, firstDownloadUrl(entry), dlTarget.getParent());
                return dlTarget;
            }
        }

        String[] suffixes = MODEL_SUFFIXES;
        // 外部目录按「模板模型标识」注册，其目录名不一定等于模型标识
        // （如 template=anime-face-detector 落在 /opt/ai-starter/models/anime-face）。
        // 因此这里按标识取出目录，再在目录内找模型文件，两种命名都能命中。
        Path externalDir = findExternalDirectory(modelId);
        for (String suffix : suffixes) {
            Path exact = root.resolve(modelId + suffix);
            if (Files.exists(exact)) {
                return exact;
            }
            // 「每模型一目录」布局：<模型根>/<模型id>/model<suffix>
            Path inModelDir = root.resolve(modelId).resolve("model" + suffix);
            if (Files.exists(inModelDir)) {
                return inModelDir;
            }
            // 已注册的外部目录：<外部目录>/model<suffix>
            if (externalDir != null) {
                Path inExternal = externalDir.resolve("model" + suffix);
                if (Files.exists(inExternal)) {
                    return inExternal;
                }
            }
            Path fromCp = resolveClasspathResource(modelId + suffix);
            if (fromCp != null) {
                return fromCp;
            }
            Path fromCpModels = resolveClasspathResource(CLASSPATH_MODEL_PREFIX + modelId + suffix);
            if (fromCpModels != null) {
                return fromCpModels;
            }
            Path fromCpOnnx = resolveClasspathResource(CLASSPATH_MODEL_ONNX + modelId + suffix);
            if (fromCpOnnx != null) {
                return fromCpOnnx;
            }
            Path fromCpPytorch = resolveClasspathResource(CLASSPATH_MODEL_PYTORCH + modelId + suffix);
            if (fromCpPytorch != null) {
                return fromCpPytorch;
            }
            Path fromCpPaddle = resolveClasspathResource(CLASSPATH_MODEL_PADDLE + modelId + suffix);
            if (fromCpPaddle != null) {
                return fromCpPaddle;
            }
            Path fromCpTf = resolveClasspathResource(CLASSPATH_MODEL_TENSORFLOW + modelId + suffix);
            if (fromCpTf != null) {
                return fromCpTf;
            }
            Path fromCpSafetensors = resolveClasspathResource(CLASSPATH_MODEL_SAFETENSORS + modelId + suffix);
            if (fromCpSafetensors != null) {
                return fromCpSafetensors;
            }
        }

        if (Files.isDirectory(root)) {
            try (Stream<Path> stream = Files.walk(root)) {
                // 只返回真实存在的文件：此前 orElse 直接给了 root.resolve(modelId+".onnx")，
                // 哪怕该文件不存在也会「解析成功」，于是下载分支永远走不到，
                // 表现为「注册了 downloadUrl 却从不下载，最后报模型文件缺失」。
                Path found = stream
                        .filter(path -> {
                            String name = path.getFileName().toString().toLowerCase();
                            for (String suffix : suffixes) {
                                if (name.equalsIgnoreCase(modelId + suffix)) {
                                    return true;
                                }
                            }
                            return false;
                        })
                        .findFirst()
                        .orElse(null);
                if (found != null) {
                    return found;
                }
            } catch (Exception ex) {
                log.debug("[deeplearning-engine] 模型根目录扫描失败: {} -> {}", root, ex.getMessage());
            }
        }

        // 联网下载前最后一道本地兜底：运维已通过 registerExternalDirectory 把模型放到盘上时，
        // 直接用该目录。不可达镜像的连接/读取超时会耗掉数十秒，且下载到的也是同一模型的另一份拷贝。
        // 放在此处而非方法开头，是为了不打乱上面 classpath / modelRoot 的既有解析顺序。
        Path external = findExternalDirectory(modelId);
        if (external != null) {
            return external;
        }

        // 本地全部未命中，尝试远程下载
        Path downloaded = tryDownloadFromRemote(modelId, entry);
        if (downloaded != null) {
            return downloaded;
        }

        // 到此本地、内嵌、下载全部落空：返回 null 而不是一个「看起来像模型文件」的路径。
        // 该方法契约是「返回本地可读路径」，返回不存在的路径会让调用方/清单误判成已就绪
        // （实测曾出现「清单显示已就绪、推理时报文件不存在」）。
        log.debug("[deeplearning-engine] 模型未就绪（本地/内嵌/下载均未命中）: {}", modelId);
        return null;
    }

    /**
     * 确保模型文件就绪并返回其本地路径：命中下载缓存直接返回，否则按 downloadUrl 及镜像下载。
     *
     * <p>与 {@link #resolveModelPath(String)} 的区别：后者在模型根目录存在时会先遍历目录并
     * 提前返回兜底路径，不触发下载；本方法专用于「模型文件由 Java 侧代管下载」的场景
     * （如外部 CLI 只接受本地模型文件路径）。</p>
     *
     * @param modelId 模型标识
     * @return 本地文件路径；未注册、无下载地址或下载失败返回 空
     */
    public static Path ensureDownloaded(String modelId) {
        Entry entry = REGISTRY.get(modelId);
        if (entry == null || entry.downloadUrl() == null || entry.downloadUrl().isBlank()) {
            return null;
        }
        Path cached = cachedDownloadTarget(modelId, entry);
        if (cached != null) {
            // 缓存命中时补齐 downloadFiles 声明的缺失附属文件（已存在则幂等跳过）
            downloadDeclaredFiles(modelId, entry, firstDownloadUrl(entry), cached.getParent());
            return cached;
        }
        return tryDownloadFromRemote(modelId, entry);
    }

    /**
     * 从下载缓存目录解析已缓存模型文件（如 GGUF）。
     *
     * @param modelId 模型标识
     * @param entry   注册条目
     * @return 命中缓存的路径；未命中返回 空
     */
    private static Path cachedDownloadTarget(String modelId, Entry entry) {
        Path downloadDir = extractRoot.resolve(DOWNLOAD_DIR).resolve(modelId);
        String fileName = resolveDownloadFileName(entry);
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        Path target = downloadDir.resolve(fileName);
        try {
            if (Files.isRegularFile(target) && Files.size(target) > 0) {
                log.info("[deeplearning-engine] 命中 GGUF 下载缓存: {} -> {}", modelId, target);
                return target;
            }
        } catch (Exception e) {
            log.debug("[deeplearning-engine] 缓存检查失败: {} -> {}", modelId, e.getMessage());
        }
        return null;
    }

    /**
     * 尝试从 Entry 配置的 downloadurl 下载模型。
     *
     * <p>downloadUrl 支持以分隔符（逗号/分号/竖线，含中文标点）或空白配置多个候选地址，
     * 与备用镜像地址（{@link Entry#downloadMirrors()}）合并去重后按序依次尝试，
     * 任一地址下载成功即返回，全部失败返回 空。</p>
     *
     * @param modelId 模型标识
     * @param entry   注册条目
     * @return 下载后的本地路径，下载失败返回 空
     */
    private static Path tryDownloadFromRemote(String modelId, Entry entry) {
        if (entry == null || entry.downloadUrl() == null || entry.downloadUrl().isBlank()) {
            return null;
        }
        List<String> urls = splitDownloadUrls(entry.downloadUrl());
        if (entry.downloadMirrors() != null) {
            for (String mirror : entry.downloadMirrors()) {
                if (mirror != null && !mirror.isBlank() && !urls.contains(mirror)) {
                    urls.add(mirror);
                }
            }
        }
        if (urls.isEmpty()) {
            log.warn("[deeplearning-engine] downloadUrl 未解析出有效下载地址: {}", modelId);
            return null;
        }
        Path downloadDir = extractRoot.resolve(DOWNLOAD_DIR).resolve(modelId);
        String fileName = resolveDownloadFileName(entry);
        if (fileName == null || fileName.isBlank()) {
            fileName = modelId + MODEL_SUFFIXES[0];
        }
        Path target = downloadDir.resolve(fileName);

        try {
            if (Files.exists(target) && Files.size(target) > 0) {
                log.info("[deeplearning-engine] 模型已存在缓存，跳过下载: {} -> {}", modelId, target);
                return finishDownload(modelId, entry, urls.getFirst(), target, downloadDir);
            }
        } catch (IOException e) {
            log.debug("[deeplearning-engine] 模型缓存检查失败: {} -> {}", modelId, e.getMessage());
        }

        Throwable lastError = null;
        for (String url : urls) {
            try {
                log.info("[deeplearning-engine] 开始下载模型: {} -> {}", modelId, url);
                Files.createDirectories(downloadDir);
                Path downloaded = downloader.download(url, target, loggingProgressListener(modelId, fileName));
                log.info("[deeplearning-engine] 模型下载完成: {} -> {}", modelId, downloaded);
                return finishDownload(modelId, entry, url, downloaded, downloadDir);
            } catch (Exception e) {
                lastError = e;
                log.warn("[deeplearning-engine] 下载模型失败（将尝试下一个地址）: {} -> {}: {}", modelId, url, e.getMessage(), e);
            }
        }
        log.warn("[deeplearning-engine] 远程下载模型全部失败: {} -> {}: {}",
                modelId, entry.downloadUrl(), lastError == null ? "未知错误" : lastError.getMessage());
        return null;
    }

    /**
     * 构建输出到日志的下载进度监听器：有总大小时每 10% 打印一次，无总大小时按回调节奏打印。
     *
     * @param modelId  模型标识
     * @param fileName 下载文件名
     * @return 进度监听器
     */
    private static DownloadProgressListener loggingProgressListener(String modelId, String fileName) {
        return (file, bytesDone, totalBytes) -> {
            if (totalBytes > 0) {
                int percent = (int) (bytesDone * 100 / totalBytes);
                if (percent % 10 == 0) {
                    log.info("[deeplearning-engine] 模型下载进度: {} | {} | {} MB / {} MB ({}%)",
                            modelId, file, bytesDone / (1024 * 1024), totalBytes / (1024 * 1024), percent);
                }
            } else {
                log.info("[deeplearning-engine] 模型下载进度: {} | {} | 已下载 {} MB",
                        modelId, file, bytesDone / (1024 * 1024));
            }
        };
    }

    /**
     * 完成下载后续处理：附加文件下载、解压等。
     *
     * @param modelId    模型标识
     * @param entry      注册条目
     * @param baseUrl    实际使用的下载地址
     * @param target     下载后的文件
     * @param downloadDir 下载目录
     * @return 最终可加载路径
     */
    private static Path finishDownload(String modelId, Entry entry, String baseUrl, Path target, Path downloadDir) {
        try {
            // Entry.downloadFiles 声明的附属文件清单：相对路径以实际下载成功的 baseUrl 为基准拼接
            downloadDeclaredFiles(modelId, entry, baseUrl, downloadDir);
            // ONNX .onnx 可能附带同名权重文件：优先下载标准命名的 .onnx_数据（多文件导出），
 // 其次兼容遗留的 .extra_文件 命名
            if (target.toString().toLowerCase().endsWith(MODEL_SUFFIXES[0])) {
                String fileName = target.getFileName().toString();
                String[] extraSuffixes = {
                        fileName + ONNX_DATA_SUFFIX,          // model.onnx -> model.onnx_data
                        fileName.substring(0, fileName.length() - MODEL_SUFFIXES[0].length()) + ONNX_DATA_SUFFIX +
                                ".onnx", // 模型.onnx_数据（兜底）
                        fileName + ONNX_EXTRA_FILE_SUFFIX, // 模型.onnx.extra_文件（兼容）
                };
                for (String extraName : extraSuffixes) {
                    Path extraFile = target.resolveSibling(extraName);
                    if (Files.exists(extraFile) && Files.size(extraFile) > 0) {
                        log.info("[deeplearning-engine] ONNX 附加文件已存在: {}", extraFile);
                        continue;
                    }
                    String extraUrl = baseUrl.substring(0, baseUrl.lastIndexOf('/') + 1) + extraName;
                    try {
                        log.info("[deeplearning-engine] 开始下载 ONNX 附加文件: {} -> {}", modelId, extraUrl);
                        downloader.download(extraUrl, extraFile);
                        if (Files.exists(extraFile) && Files.size(extraFile) > 0) {
                            log.info("[deeplearning-engine] ONNX 附加文件下载完成: {} -> {}", modelId, extraFile);
                        } else {
                            log.warn("[deeplearning-engine] ONNX 附加文件为空，继续尝试: {}", extraUrl);
                        }
                    } catch (Exception e) {
                        log.warn("[deeplearning-engine] 下载 ONNX 附加文件失败（部分模型不需要）: {} -> {}: {}", modelId, extraUrl,
                                 e.getMessage(), e);
                    }
                }
            }

 // Safetensors 分片模型可能附带同名 .safetensors.索引.json，自动下载
            if (target.toString().toLowerCase().endsWith(MODEL_SUFFIXES[5])) {
                Path indexFile = target.resolveSibling(target.getFileName() + SAFETENSORS_INDEX_SUFFIX);
                if (!Files.exists(indexFile) || Files.size(indexFile) == 0) {
                    String indexUrl = baseUrl + SAFETENSORS_INDEX_SUFFIX;
                    try {
                        log.info("[deeplearning-engine] 开始下载 Safetensors 索引文件: {} -> {}", modelId, indexUrl);
                        downloader.download(indexUrl, indexFile);
                        log.info("[deeplearning-engine] Safetensors 索引文件下载完成: {} -> {}", modelId, indexFile);
                    } catch (Exception e) {
                        log.debug("[deeplearning-engine] 下载 Safetensors 索引文件失败（单文件模型无索引）: {} -> {}: {}", modelId,
                                  indexUrl, e.getMessage());
                    }
                }
            }

            if (entry.compress() && target.toString().toLowerCase().endsWith(".zip")) {
                Path unzipDir = downloadDir.resolve(modelId + "_unzipped");
                if (Files.exists(unzipDir)) {
                    log.info("[deeplearning-engine] 解压目录已存在，跳过解压: {}", unzipDir);
                } else {
                    log.info("[deeplearning-engine] 开始解压模型: {} -> {}", target, unzipDir);
                    unzip(target, unzipDir);
                    log.info("[deeplearning-engine] 模型解压完成: {}", unzipDir);
                }
                if (entry.downloadFileName() != null && !entry.downloadFileName().isBlank()) {
                    Path resolved = unzipDir.resolve(entry.downloadFileName());
                    if (Files.exists(resolved)) {
                        return resolved;
                    }
                }
                return unzipDir;
            }

            return target;
        } catch (Exception e) {
            log.warn("[deeplearning-engine] 模型下载后处理失败: {} -> {}: {}", modelId, baseUrl, e.getMessage(), e);
            return target;
        }
    }

    /**
     * 下载 {@link Entry#downloadFiles()} 声明的附属文件清单（主文件之外需一并下载的词表、配置等）。
     *
     * <p>解析规则：</p>
     * <ul>
     *   <li>绝对 URL（http/https 开头）原样下载；</li>
     *   <li>相对路径按候选基地址的目录拼接：优先实际下载成功的地址（preferredBaseUrl），
     *       其次 {@link Entry#downloadUrl()} 的各候选地址（支持分隔符配置多个）与
     *       {@link Entry#downloadMirrors()}，按序尝试直到成功；</li>
     *   <li>目标文件名取 URL 最后一段（剥离查询串与锚点），平铺落盘于 {@code downloadDir}；</li>
     *   <li>已存在且非空的文件跳过（幂等）；</li>
     *   <li>单个附属文件下载失败仅告警，不阻断主文件加载。</li>
     * </ul>
     *
     * @param modelId          模型标识
     * @param entry            注册条目
     * @param preferredBaseUrl 相对路径首选拼接基准（主文件实际下载成功的地址），可为 空
     * @param downloadDir      附属文件落盘目录（主文件所在目录）
     */
    private static void downloadDeclaredFiles(String modelId, Entry entry, String preferredBaseUrl, Path downloadDir) {
        List<String> files = entry == null ? null : entry.downloadFiles();
        if (CollectionUtils.isEmpty(files) || downloadDir == null) {
            return;
        }
        // 相对路径候选基地址：实际下载成功地址优先，其次主地址的各候选地址与镜像（去重、保持顺序）
        List<String> bases = Wraps.list();
        addBaseUrl(bases, preferredBaseUrl);
        for (String url : splitDownloadUrls(entry.downloadUrl())) {
            addBaseUrl(bases, url);
        }
        if (entry.downloadMirrors() != null) {
            for (String mirror : entry.downloadMirrors()) {
                addBaseUrl(bases, mirror);
            }
        }
        for (String spec : files) {
            if (spec == null || spec.isBlank()) {
                continue;
            }
            String trimmed = spec.trim();
            boolean absolute = trimmed.startsWith("http://") || trimmed.startsWith("https://");
            String fileName = lastSegment(trimmed);
            if (StringUtils.isBlank(fileName)) {
                log.warn("[deeplearning-engine] 附属文件名无法解析，跳过: {} -> {}", modelId, trimmed);
                continue;
            }
            Path target = downloadDir.resolve(fileName);
            try {
                if (Files.isRegularFile(target) && Files.size(target) > 0) {
                    log.debug("[deeplearning-engine] 附属文件已存在，跳过: {} -> {}", modelId, target);
                    continue;
                }
            } catch (IOException e) {
                log.debug("[deeplearning-engine] 附属文件存在性检查失败: {} -> {}", target, e.getMessage());
            }
            boolean done = false;
            if (absolute) {
                done = downloadDeclaredFile(modelId, trimmed, target, downloadDir);
            } else {
                for (String base : bases) {
                    int cut = base.lastIndexOf('/');
                    if (cut < 0) {
                        continue;
                    }
                    if (downloadDeclaredFile(modelId, base.substring(0, cut + 1) + trimmed, target, downloadDir)) {
                        done = true;
                        break;
                    }
                }
            }
            if (!done) {
                log.warn("[deeplearning-engine] 附属文件全部地址下载失败（不影响主文件加载）: {} -> {}", modelId, trimmed);
            }
        }
    }

    /**
     * 追加候选基地址（非空且去重）。
     *
     * @param bases 候选列表
     * @param url   地址
     */
    private static void addBaseUrl(List<String> bases, String url) {
        if (StringUtils.isNotBlank(url) && !bases.contains(url)) {
            bases.add(url);
        }
    }

    /**
     * 取 URL 最后一段作为目标文件名（剥离查询串与锚点）。
     *
     * @param url 地址
     * @return 文件名，无法解析返回 空
     */
    private static String lastSegment(String url) {
        String clean = url;
        int cut = clean.indexOf('?');
        if (cut >= 0) {
            clean = clean.substring(0, cut);
        }
        cut = clean.indexOf('#');
        if (cut >= 0) {
            clean = clean.substring(0, cut);
        }
        int slash = clean.lastIndexOf('/');
        String name = slash >= 0 ? clean.substring(slash + 1) : clean;
        return name.trim();
    }

    /**
     * 下载单个附属文件。
     *
     * @param modelId     模型标识
     * @param url         远程地址
     * @param target      本地目标路径
     * @param downloadDir 落盘目录
     * @return 是否成功落盘（非空）
     */
    private static boolean downloadDeclaredFile(String modelId, String url, Path target, Path downloadDir) {
        try {
            log.info("[deeplearning-engine] 开始下载附属文件: {} -> {}", modelId, url);
            Files.createDirectories(downloadDir);
            downloader.download(url, target);
            if (Files.isRegularFile(target) && Files.size(target) > 0) {
                log.info("[deeplearning-engine] 附属文件下载完成: {} -> {}", modelId, target);
                return true;
            }
            log.warn("[deeplearning-engine] 附属文件为空: {} -> {}", modelId, url);
        } catch (Exception e) {
            log.warn("[deeplearning-engine] 下载附属文件失败（将尝试下一个地址）: {} -> {}: {}", modelId, url, e.getMessage(), e);
        }
        return false;
    }

    /**
     * 解析配置中的相对/绝对/类路径 路径。
     *
     * @param configured 配置路径
     * @return 本地 路径，找不到返回 空
     */
    public static Path resolveConfiguredPath(String configured) {
        if (StringUtils.isBlank(configured)) {
            return null;
        }
        String path = configured.trim().replace('\\', '/');
        if (path.startsWith(CLASSPATH_PREFIX)) {
            return resolveClasspathResource(path.substring(CLASSPATH_PREFIX.length()).replaceFirst("^/+", ""));
        }

        Path absolute = Paths.get(configured);
        if (absolute.isAbsolute() && Files.exists(absolute)) {
            return absolute;
        }

        Path underRoot = Paths.get(modelRootDir).resolve(configured);
        if (Files.exists(underRoot)) {
            return underRoot;
        }

        // 相对当前工作目录
        if (Files.exists(absolute)) {
            return absolute.toAbsolutePath().normalize();
        }

 // 类路径 多种前缀尝试
        Path cp1 = resolveClasspathResource(path);
        if (cp1 != null) {
            return cp1;
        }
        Path cp2 = resolveClasspathResource(CLASSPATH_MODEL_PREFIX + path);
        if (cp2 != null) {
            return cp2;
        }
        Path cp3 = resolveClasspathResource(CLASSPATH_MODEL_ONNX + path);
        if (cp3 != null) {
            return cp3;
        }
        Path cp4 = resolveClasspathResource(CLASSPATH_MODEL_PYTORCH + path);
        if (cp4 != null) {
            return cp4;
        }
        Path cp5 = resolveClasspathResource(CLASSPATH_MODEL_PADDLE + path);
        if (cp5 != null) {
            return cp5;
        }
        Path cp6 = resolveClasspathResource(CLASSPATH_MODEL_TENSORFLOW + path);
        if (cp6 != null) {
            return cp6;
        }
        Path cp7 = resolveClasspathResource(CLASSPATH_MODEL_SAFETENSORS + path);
        if (cp7 != null) {
            return cp7;
        }
        // 仅文件名
        int slash = path.lastIndexOf('/');
        if (slash >= 0) {
            Path byName = resolveClasspathResource(path.substring(slash + 1));
            if (byName != null) {
                return byName;
            }
        }
        return null;
    }

    /**
     * 从 类路径 / JAR 解析资源；文件: 直接返回，jar: 解压到缓存。
     *
     * @param resourcePath 资源路径（无 类路径: 前缀）
     * @return 本地 路径 或 空
     */
    public static Path resolveClasspathResource(String resourcePath) {
        if (StringUtils.isBlank(resourcePath)) {
            return null;
        }
        String normalized = resourcePath.replace('\\', '/').replaceFirst("^/+", "");
        Path cached = CLASSPATH_CACHE.get(normalized);
        if (cached != null && Files.exists(cached)) {
            return cached;
        }

        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = ModelRegistry.class.getClassLoader();
        }
        URL url = loader.getResource(normalized);
        if (url == null) {
            url = ModelRegistry.class.getClassLoader().getResource(normalized);
        }
        if (url == null) {
            return null;
        }

        try {
            if ("file".equalsIgnoreCase(url.getProtocol())) {
                Path filePath = Paths.get(url.toURI());
                if (Files.exists(filePath)) {
                    CLASSPATH_CACHE.put(normalized, filePath);
                    return filePath;
                }
            }
            Path extracted = extractClasspathResource(normalized, url);
            CLASSPATH_CACHE.put(normalized, extracted);
            return extracted;
        } catch (Exception ex) {
            log.warn("[deeplearning-engine] classpath 模型解析失败: {} -> {}", normalized, ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * extract类路径resource
     * @param resourcePath resource路径
     * @param url url
     * @return extract类路径resource的结果
     * @throws IOException 异常
    */
    private static Path extractClasspathResource(String resourcePath, URL url) throws IOException {
        Path target = extractRoot.resolve(resourcePath);
        Files.createDirectories(target.getParent());
        if (Files.exists(target) && Files.size(target) > 0 && isUpToDate(target, url)) {
            return target;
        }
        try (InputStream in = url.openStream()) {
            if (in == null) {
                throw new IOException("resource stream is null: " + resourcePath);
            }
            Path tmp = Files.createTempFile(target.getParent(), TEMP_FILE_PREFIX, PART_SUFFIX);
            try {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                Files.deleteIfExists(tmp);
                throw ex;
            }
        }
        log.info("[deeplearning-engine] classpath 模型已解压: {} -> {}", resourcePath, target);
        return target;
    }

    /**
     * 校验已解压的缓存文件是否与 类路径 资源一致（按大小比对，避免模型 jar 更新后继续使用旧缓存）。
     *
     * <p>jar: 资源通过 {@link URL#openConnection()} 获取 {@code Content-Length}；
     * 文件: 资源直接比对文件大小。大小未知时保守返回 false，触发重新解压。</p>
     *
     * @param target 缓存文件
     * @param url    类路径 资源 URL
     * @return true 表示缓存与资源一致
     */
    private static boolean isUpToDate(Path target, URL url) {
        try {
            long remote;
            if ("file".equalsIgnoreCase(url.getProtocol())) {
                Path src = Paths.get(url.toURI());
                remote = Files.size(src);
            } else {
                remote = url.openConnection().getContentLengthLong();
            }
            return remote > 0 && remote == Files.size(target);
        } catch (Exception ex) {
            log.debug("[deeplearning-engine] classpath 模型缓存校验失败: {}", ex.getMessage());
            return false;
        }
    }

    /**
     * 创建懒加载 itranslator 包装。
     *
     * @param modelId   模型标识
     * @param modelPath 模型路径
     * @return ITranslator
     */
    public static ITranslator<Object, Object> createTranslator(String modelId, Path modelPath) {
        return createTranslator(modelId, modelPath, null);
    }

    /**
     * 创建懒加载 Translator（可携带运行参数）。
     *
     * @param modelId  模型标识
     * @param modelPath 模型路径（可空，懒解析）
     * @param options  运行参数（阈值/iou阈值/输入大小/candidates 等，可空）
     * @return 懒加载 Translator
     */
    public static ITranslator<Object, Object> createTranslator(String modelId, Path modelPath, Map<String,
            Object> options) {
        Entry entry = REGISTRY.get(modelId);
        if (entry == null) {
            throw new IllegalStateException("Model not registered: " + modelId);
        }
        return new LazyDjlTranslator(modelId, modelPath, entry.translatorClassName(), options);
    }

    /**
     * 通过 SPI 扫描所有 模型registrar 并触发类加载/注册。
     */
    public static void discoverAll() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        String resource = "META-INF/extensions/" + ModelRegistrar.class.getName();
        try {
            Enumeration<URL> urls = loader.getResources(resource);
            int count = 0;
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                try (InputStream in = url.openStream();
                     BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        line = line.trim();
                        if (line.isEmpty() || line.startsWith("#")) {
                            continue;
                        }
                        String className = line.contains("=") ? line.substring(line.indexOf('=') + 1).trim() : line;
                        try {
                            ReflectUtils.forName(className, loader);
                            count++;
                        } catch (Throwable ex) {
                            log.warn("[deeplearning-engine] ModelRegistrar load failed: {} -> {}", className,
                                     ex.getMessage(), ex);
                        }
                    }
                }
            }
            log.info("[deeplearning-engine] ModelRegistry SPI loaded {} registrar class(es), entries={}", count,
                     REGISTRY.size());
        } catch (Exception e) {
            log.warn("[deeplearning-engine] ModelRegistrar discover error: {}", e.getMessage(), e);
        }
    }

    /**
     * 懒加载 DJL Translator：首次推理时才实例化模型。
     */
    private static final class LazyDjlTranslator implements ITranslator<Object, Object>, AutoCloseable,
            DetectionConfigurable, TranslatorUnwrappable {

        /**
         * 模型标识
        */
        private final String modelId;
        /**
         * 模型路径
        */
        private final Path modelPath;
        /**
         * Translatorclass名称
        */
        private final String translatorClassName;
        /**
         * 运行参数（阈值 等，首次实例化前可注入）
        */
        private volatile Map<String, Object> options;
        /**
         * delegate
        */
        private volatile ITranslator<Object, Object> delegate;

        /**
         * 创建 lazydjltranslator 实例
         * @param modelId 模型标识
         * @param modelPath 路径
         * @param translatorClassName translator类名称
         * @return LazyDjlTranslator的结果
         */
        private LazyDjlTranslator(String modelId, Path modelPath, String translatorClassName) {
            this(modelId, modelPath, translatorClassName, null);
        }

        /**
         * 创建 lazydjltranslator 实例（携带运行参数）。
         *
         * @param modelId 模型标识
         * @param modelPath 模型路径
         * @param translatorClassName translator类名称
         * @param options 运行参数（可空）
         * @return LazyDjlTranslator的结果
         */
        private LazyDjlTranslator(String modelId, Path modelPath, String translatorClassName,
                                  Map<String, Object> options) {
            this.modelId = modelId;
            this.modelPath = modelPath;
            this.translatorClassName = translatorClassName;
            this.options = options;
        }

        /**
         * 注入运行参数。
         * <p>模型尚未实例化时，记录参数供构造期注入；已实例化时，若底层 Translator
         * 实现了 {@link DetectionConfigurable}，则转发给其实例，从而让阈值等参数
         * 在运行期热更新（否则仅首次调用前生效，改配置不会生效）。</p>
         *
         * @param options 参数键值对
         */
        @Override
        public void configure(Map<String, Object> options) {
            if (CollectionUtils.isEmpty(options)) {
                return;
            }
            synchronized (this) {
                if (delegate == null) {
                    this.options = Wraps.linkedMap(options);
                    return;
                }
                if (delegate instanceof DetectionConfigurable configurable) {
                    configurable.configure(options);
                    return;
                }
                log.warn("[deeplearning-engine] 模型 {} 已初始化且不支持运行期参数注入: {}", modelId, options.keySet());
            }
        }

        /**
         * Ensure
         *
         * @return ensure的结果
         */
        private ITranslator<Object, Object> ensure() {
            if (delegate == null) {
                synchronized (this) {
                    if (delegate == null) {
                        Path path = modelPath;
                        if (path == null || !Files.exists(path)) {
                            path = resolveModelPath(modelId);
                        }
                        // 合并模型级持久化参数：显式 options 优先
                        Map<String, Object> effective = ModelParams.merge(modelId, options);
                        String deviceSetting = ModelParams.deviceOf(modelId);
                        if (deviceSetting == null && effective.get(ModelParams.KEY_DEVICE) != null) {
                            deviceSetting = String.valueOf(effective.get(ModelParams.KEY_DEVICE));
                        }
                        // 归一化后的设备名交给 DJL 工厂（cpu / gpu）
                        if (StringUtils.isNotBlank(deviceSetting)) {
                            effective.put(ModelParams.KEY_DEVICE, DeviceSelector.resolve(deviceSetting));
                        }
                        Object translator = newTranslatorInstance(translatorClassName,
                                effective.isEmpty() ? null : effective);
                        if (translator instanceof ITranslator<?, ?> itranslator) {
    // 原生 itranslator：直接包装，不经过 DJL
                            delegate = new ITranslatorDelegate(modelId, path, itranslator);
                        } else {
                            Translator<?, ?> djlTranslator = (Translator<?, ?>) translator;
                            String engine = DjlModelFactory.resolveEngine(path);
                            delegate = new DjlModelTranslator(modelId, path, engine, deviceSetting, djlTranslator);
                        }
                    }
                }
            }
            return delegate;
        }

        /**
         * 名称
        */
        @Override
        public String name() {
            return modelId;
        }

        /**
         * Translate
        */
        @Override
        public Object translate(Object input) {
            return ensure().translate(input);
        }

        /**
         * 关闭
        */
        @Override
        public void close() {
            if (delegate != null) {
                if (delegate instanceof AutoCloseable closeable) {
                    try {
                        closeable.close();
                    } catch (Exception e) {
                        log.debug("[model] 关闭资源失败，已忽略: {}", e.getMessage());
                    }
                }
            }
        }

        /**
         * 返回内部真实 Translator 实例（初始化后）。
         *
         * @return 已初始化的内部 Translator
         */
        public ITranslator<Object, Object> unwrap() {
            return ensure();
        }

        /**
         * 解包最内层真实 Translator，使懒加载包装对能力判定（instanceof）透明。
         *
         * @return 真实 Translator 实例（已初始化）
         */
        @Override
        public Object unwrapTranslator() {
            ITranslator<Object, Object> initialized = ensure();
            if (initialized instanceof ITranslatorDelegate delegate) {
                return delegate.rawTranslator();
            }
            return initialized;
        }
    }

    /**
     * 新translatorinstance
     *
     * @param translatorClassName translator类名称
     * @return 新translatorinstance的结果
     */
    @SuppressWarnings("unchecked")
    private static Object newTranslatorInstance(String translatorClassName) {
        return newTranslatorInstance(translatorClassName, null);
    }

    /**
     * 实例化 Translator：期权 非空时优先带参构造
     * （{@code ctor(DetectionConfiguration)} → {@code ctor(Map)}），均不可用则回退无参默认值。
     *
     * @param translatorClassName Translator 类名
     * @param options 运行参数（可空）
     * @return Translator 实例
     */
    private static Object newTranslatorInstance(String translatorClassName, Map<String, Object> options) {
        try {
            Class<?> translatorClass = ReflectUtils.forName(translatorClassName);
            if (translatorClass == null) {
 // 新版 reflect工具.for名称 吞掉 CNFE 返回 空；此处转译以维持原异常路径
                throw new ClassNotFoundException(translatorClassName);
            }
            if (CollectionUtils.isNotEmpty(options)) {
                com.chua.deeplearning.support.ai.DetectionConfiguration cfg =
                        new com.chua.deeplearning.support.ai.DetectionConfiguration.DetectionConfigurationBuilder()
                                .systemOption(Wraps.linkedMap(options))
                                .build();
                // 优先带参构造：ctor(DetectionConfiguration) → ctor(Map)，均不可用则回退无参默认值
                Object cfgInstance = ReflectUtils.instantiate(translatorClass, cfg);
                if (cfgInstance != null) {
                    return cfgInstance;
                }
                Object mapInstance = ReflectUtils.instantiate(translatorClass, Wraps.linkedMap(options));
                if (mapInstance != null) {
                    return mapInstance;
                }
                log.warn("[deeplearning-engine] Translator {} 不支持运行参数注入（缺少 DetectionConfiguration/Map 构造），使用默认值: {}",
                        translatorClassName, options.keySet());
            }
            Object instance = ReflectUtils.instantiate(translatorClass);
            if (instance == null) {
                throw new IllegalStateException(
                        "实例化 Translator 失败: " + translatorClassName
                                + "（若提示缺少无参构造，请补充 public XxxTranslator() 或默认参数构造）");
            }
            return instance;
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException("Translator 类不可用: " + translatorClassName, ex);
        }
    }

    /**
     * 原生 {@link ITranslator} 包装器。
     *
     * <p>用于将实现自有 {@link ITranslator} 接口的翻译器（不依赖 DJL）适配为
     * {@link DjlModelTranslator} 兼容的委托。此类与 {@link DjlModelTranslator}
     * 具有相同的对外形态（名称/translate/关闭），便于 lazydjltranslator 统一持有。</p>
     */
    private static final class ITranslatorDelegate implements ITranslator<Object, Object>, AutoCloseable,
            DetectionConfigurable {

        /**
         * 模型标识
         */
        private final String modelId;
        private final ITranslator<?, ?> translator;

        /**
         * 将运行参数转发给底层 Translator。
         *
         * <p>优先走 {@link DetectionConfigurable}；未实现该接口时按字段名反射回写，
         * 使裸 ONNX Runtime 链路（OCR 检测/识别、方向分类等）的阈值类参数
         * 在模型已加载后仍可热更新。</p>
         *
         * @param options 参数键值对
         */
        @Override
        public void configure(Map<String, Object> options) {
            if (translator instanceof DetectionConfigurable configurable) {
                configurable.configure(options);
                return;
            }
            if (CollectionUtils.isNotEmpty(options)) {
                ModelParams.applyTo(translator, options);
            }
        }

        /**
         * 创建 itranslatordelegate 实例
         * @param modelId 模型标识
         * @param modelPath 路径
         * @param translator itranslator
         * @return ITranslatorDelegate的结果
         */
        private ITranslatorDelegate(String modelId, Path modelPath, ITranslator<?, ?> translator) {
            this.modelId = modelId;
            this.translator = translator;
            injectModelPath(translator, modelId, modelPath);
        }

        /**
         * 返回被包装的原生 Translator 实例。
         *
         * @return 原生 Translator
         */
        Object rawTranslator() {
            return translator;
        }

        /**
         * 若原生 Translator 提供 {@code setModelPath(String)} 方法，则通过反射注入
         * Registry 中声明的相对路径（类路径 资源或下载缓存路径）。
         *
         * @param translator 原生 Translator 实例
         * @param modelId    模型 标识（降级：entry 路径为空时使用 模型标识.后缀）
         * @param modelPath  解析后的模型绝对路径
         */
        private static void injectModelPath(ITranslator<?, ?> translator, String modelId, Path modelPath) {
            if (translator == null) {
                return;
            }
            try {
                String value = null;
                Entry entry = REGISTRY.get(modelId);
                if (entry != null && entry.relativePath() != null && !entry.relativePath().isBlank()) {
                    // 1) 优先解析 entry.relativePath() 为文件系统绝对路径（classpath URL 转为 file path）
                    String resolved = resolveToAbsolutePathString(entry.relativePath());
                    // 只有真能落到存在的文件才采用：resolveToAbsolutePathString 在解析失败时会原样返回
                    // 相对串，若直接用会把调用方传进来的真实权重路径（modelPath）覆盖成不存在的路径，
                    // 外部模型随即报「未找到匹配 *.onnx」。
                    if (resolved != null && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(resolved))) {
                        value = resolved;
                    }
                }
                if (value == null && modelPath != null) {
                    value = modelPath.toString();
                }
                ReflectUtils.invoke(translator, "setModelPath", void.class, new Class<?>[]{String.class}, value);
                log.info("[deeplearning-engine] injectModelPath {} -> {}", modelId, value);
            } catch (Throwable ex) {
 // reflect工具.invoke 不抛 检查 异常（无 设置模型路径 时返回 空 或内部吞掉），
                // 该 translator 不接受注入或注入失败时静默跳过
                log.debug("[deeplearning-engine] injectModelPath failed for {}: {}", modelId, ex.getMessage());
            }
        }

        /**
         * 将 entry.relative路径() 解析为文件系统绝对路径字符串。
         *
         * <p>优先级：</p>
         * <ol>
         *   <li>如果传入参数已是绝对路径且存在 → 直接返回</li>
         *   <li>classpath: 前缀 → 通过 getResource 解析为 file URL</li>
         *   <li>裸相对路径 → 通过 getResource 解析为 file URL</li>
         *   <li>否则返回原字符串（让 translator 内部再尝试）</li>
         * </ol>
         * @param configured configured
         * @return resolve转为absolute路径字符串的结果
         */
        private static String resolveToAbsolutePathString(String configured) {
            if (StringUtils.isBlank(configured)) {
                return null;
            }
            String rel = configured;
            if (rel.startsWith("classpath:")) {
                rel = rel.substring("classpath:".length());
            }
            try {
                java.net.URL url = Thread.currentThread().getContextClassLoader().getResource(rel);
                if (url == null) {
                    url = ModelRegistry.class.getClassLoader().getResource(rel);
                }
                if (url != null && "file".equals(url.getProtocol())) {
                    try {
                        return java.nio.file.Paths.get(url.toURI()).toString();
                    } catch (java.net.URISyntaxException ue) {
                        return new java.io.File(url.getPath()).getAbsolutePath();
                    }
                }
            } catch (Throwable e) {
                log.debug("[model] 操作失败，已忽略: {}", e.getMessage());
            }
 // 兜底：原样返回（部分 translator 支持 类路径: 前缀或工作目录相对路径）
            return configured;
        }

        /**
         * 名称
        */
        @Override
        public String name() {
            return modelId;
        }

        /**
         * Translate
         *
         * @param input 输入
         * @return translate的结果
         */
        @Override
        @SuppressWarnings("unchecked")
        public Object translate(Object input) {
            return ((ITranslator<Object, Object>) translator).translate(input);
        }

        /**
         * 关闭
        */
        @Override
        public void close() {
            if (translator instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception e) {
                    log.debug("[model] 操作失败，已忽略: {}", e.getMessage());
                }
            }
        }

        /**
         * 返回原生 Translator 实例。
         *
         * @return 原生 Translator
         */
        public ITranslator<?, ?> unwrap() {
            return translator;
        }
    }

    /**
     * 模型下载器。
     * @author CH
     * @since 4.0.0
     */
    @FunctionalInterface
    public interface ModelDownloader {

        /**
         * 下载 URL 到目标路径。
         *
         * @param url    远程地址
         * @param target 本地目标路径
         * @return 实际落盘路径
         * @throws Exception 下载异常
         */
        Path download(String url, Path target) throws Exception;

        /**
         * 下载 URL 到目标路径，并回调下载进度。
         *
         * <p>默认实现忽略进度监听器，直接走 {@link #download(String, Path)}；
         * 支持进度的下载器（如 {@link DefaultModelDownloader}）应重写本方法。</p>
         *
         * @param url      远程地址
         * @param target   本地目标路径
         * @param listener 进度监听器，可为 空
         * @return 实际落盘路径
         * @throws Exception 下载异常
         */
        default Path download(String url, Path target, DownloadProgressListener listener) throws Exception {
            return download(url, target);
        }
    }

    /**
     * 模型下载进度监听器。
     *
     * @author CH
     * @since 4.0.0.51
     */
    public interface DownloadProgressListener {

        /**
         * 下载进度回调。
         *
         * <p>有总大小时按百分比变化节流回调；服务端未返回 Content-Length 时
         * {@code totalBytes} 为 -1，按固定字节数节流回调。</p>
         *
         * @param fileName   正在下载的文件名
         * @param bytesDone  已下载字节数
         * @param totalBytes 总字节数，未知时为 -1
         */
        void onProgress(String fileName, long bytesDone, long totalBytes);
    }

    /**
     * 默认模型下载器（基于 httpurlconnection）。
     */
    public static final class DefaultModelDownloader implements ModelDownloader {

        /**
         * 下载拷贝缓冲区大小（字节）
         */
        private static final int DOWNLOAD_BUFFER_SIZE = 64 * 1024;

        /**
         * 无总大小时每 N 个缓冲块回调一次进度（64KB × 256 ≈ 16MB）
         */
        private static final int PROGRESS_REPORT_CHUNKS = 256;

        /**
         * Download
        */
        @Override
        public Path download(String url, Path target) throws Exception {
            return download(url, target, null);
        }

        /**
         * Download with progress
        */
        @Override
        public Path download(String url, Path target, DownloadProgressListener listener) throws Exception {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(url);
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(DEFAULT_CONNECT_TIMEOUT);
                conn.setReadTimeout(DEFAULT_READ_TIMEOUT);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", DEFAULT_USER_AGENT);
                int code = conn.getResponseCode();
                if (code >= HTTP_REDIRECT_MIN && code < HTTP_REDIRECT_MAX) {
                    String loc = conn.getHeaderField(HEADER_LOCATION);
                    if (loc != null) {
                        return download(loc, target, listener);
                    }
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IOException("下载失败，HTTP " + code + ": " + url);
                }
                Files.createDirectories(target.getParent());
                long totalBytes = conn.getContentLengthLong();
                try (InputStream in = conn.getInputStream()) {
                    Path tmp = target.resolveSibling(target.getFileName() + PART_SUFFIX);
                    copyWithProgress(in, tmp, listener, totalBytes);
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return target;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }

        /**
         * 分块拷贝输入流到临时文件并按节流节奏回调进度；无监听器时退化为一次性拷贝。
         *
         * @param in         输入流
         * @param tmp        临时目标文件
         * @param listener   进度监听器，可为 空
         * @param totalBytes 总字节数，未知时为 -1
         * @throws IOException 读写失败
         */
        private void copyWithProgress(InputStream in, Path tmp, DownloadProgressListener listener,
                                      long totalBytes) throws IOException {
            if (listener == null) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
            String fileName = tmp.getFileName().toString();
            byte[] buffer = new byte[DOWNLOAD_BUFFER_SIZE];
            long done = 0;
            int lastPercent = -1;
            int chunkCount = 0;
            try (OutputStream out = Files.newOutputStream(tmp)) {
                int len;
                while ((len = in.read(buffer)) > 0) {
                    out.write(buffer, 0, len);
                    done += len;
                    chunkCount++;
                    if (totalBytes > 0) {
                        int percent = (int) (done * 100 / totalBytes);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            listener.onProgress(fileName, done, totalBytes);
                        }
                    } else if (chunkCount % PROGRESS_REPORT_CHUNKS == 0) {
                        listener.onProgress(fileName, done, -1);
                    }
                }
            }
        }
    }

    /**
     * 设置模型下载器。
     *
     * @param downloader 下载器
     */
    public static void setDownloader(ModelDownloader downloader) {
        ModelRegistry.downloader = downloader;
    }

    /**
     * 解压 压缩 到目标目录。
     *
     * @param zipPath 压缩 文件路径
     * @param target  目标目录
     * @throws IOException IO 异常
     */
    public static void unzip(Path zipPath, Path target) throws IOException {
        Files.createDirectories(target);
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipPath))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                Path resolved = target.resolve(entry.getName()).normalize();
                if (!resolved.startsWith(target.normalize())) {
                    throw new IOException("Zip entry 跳出目标目录: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                } else {
                    Files.createDirectories(resolved.getParent());
                    try (OutputStream out = Files.newOutputStream(resolved)) {
                        byte[] buf = new byte[UNZIP_BUFFER_SIZE];
                        int len;
                        while ((len = zis.read(buf)) > 0) {
                            out.write(buf, 0, len);
                        }
                    }
                }
                zis.closeEntry();
            }
        }
    }
}
