package com.chua.asynctask.script;

import com.chua.asynctask.spi.TaskHandler;
import com.chua.asynctask.spi.TaskResult;
import com.chua.asynctask.runtime.TaskContext;
import com.chua.common.support.task.script.ScriptProvider;
import com.chua.common.support.task.script.ScriptProviders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 脚本任务处理器：把一段脚本正文当作任务执行。
 *
 * <p>引擎由仓库公共 SPI {@link ScriptProvider} 解析（{@code groovy} / {@code js} / {@code python} …），
 * 本模块<b>不依赖任何具体脚本引擎</b>；宿主装了就可用，没装则给出可读错误。</p>
 *
 * <p>脚本可见变量：{@code task}（{@link TaskContext}）、{@code param}（业务参数原文）、
 * {@code progress}（{@code (int,String)->void}）、{@code log}（{@code (String)->void}）、
 * {@code cancelled}（{@code ()->boolean}），另按 Groovy 约定还有 {@code context}（同一个 Map）。</p>
 *
 * <p>返回值约定：{@code null}/{@code true} 视为成功；{@code false} 视为失败；
 * {@link TaskResult} 原样采用；{@link Map} 取 {@code success/message/payload}；
 * 其它值当 payload 文本。</p>
 *
 * <p>脚本正文按内容哈希落临时文件：{@link ScriptProvider} 以文件路径为缓存键，
 * 同一正文复用同一路径才能命中已编译的类。</p>
 *
 * @since 4.0.0.51
 * @author CH
 */
public final class ScriptTaskHandler implements TaskHandler {

    /**
     * 脚本临时目录（进程内共享）
     */
    private static final Path SCRIPT_DIR = createDir();

    /**
     * 已落盘路径缓存：内容哈希 → 路径
     */
    private static final Map<String, Path> PATHS = new ConcurrentHashMap<>();

    /**
     * 处理器名
     */
    private final String name;

    /**
     * 引擎名
     */
    private final String engine;

    /**
     * 脚本正文
     */
    private final String source;

    /**
     * 脚本文件
     */
    private final Path scriptPath;

    /**
     * 构造。
     *
     * @param name   处理器名
     * @param engine 引擎名（{@code groovy} / {@code js} / {@code python} …）
     * @param source 脚本正文
     */
    public ScriptTaskHandler(String name, String engine, String source) {
        if (engine == null || engine.isBlank()) {
            throw new IllegalArgumentException("脚本引擎不能为空");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("脚本正文不能为空");
        }
        this.name = name == null || name.isBlank() ? "script:" + engine : name;
        this.engine = engine.trim();
        this.source = source;
        this.scriptPath = materialize(this.engine, source);
    }

    /**
     * 支持的引擎（宿主实际装了的）。
     *
     * @return 引擎名集合
     */
    public static java.util.Set<String> engines() {
        try {
            return ScriptProviders.engines();
        } catch (Throwable error) {
            return java.util.Set.of();
        }
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public TaskResult execute(TaskContext context) throws Exception {
        ScriptProvider provider;
        try {
            provider = ScriptProviders.resolve(engine);
        } catch (Throwable error) {
            provider = null;
        }
        if (provider == null) {
            throw new IllegalStateException("脚本引擎不可用: " + engine
                    + "（当前可用: " + engines() + "，对应引擎 starter 需由宿主引入）");
        }
        Object raw = provider.executeScript(scriptPath, bindings(context));
        return toResult(raw);
    }

    /**
     * 构造脚本变量表。
     *
     * @param context 任务上下文
     * @return 变量表
     */
    private static Map<String, Object> bindings(TaskContext context) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("task", context);
        variables.put("param", context.param());
        variables.put("progress", (java.util.function.BiConsumer<Integer, String>) context::progress);
        variables.put("log", (java.util.function.Consumer<String>) context::log);
        variables.put("cancelled", (java.util.function.BooleanSupplier) context::isCancelled);
        return variables;
    }

    /**
     * 把脚本返回值归一成任务结果。
     *
     * @param raw 脚本返回值
     * @return 结果
     */
    private static TaskResult toResult(Object raw) {
        if (raw == null) {
            return TaskResult.ok();
        }
        if (raw instanceof TaskResult result) {
            return result;
        }
        if (raw instanceof Boolean flag) {
            return flag ? TaskResult.ok() : TaskResult.failed("脚本返回 false");
        }
        if (raw instanceof Map<?, ?> map) {
            Object success = map.get("success");
            Object message = map.get("message");
            Object payload = map.get("payload");
            boolean ok = success == null || Boolean.TRUE.equals(success)
                    || "true".equalsIgnoreCase(String.valueOf(success));
            return new TaskResult(ok,
                    message == null ? null : String.valueOf(message),
                    payload == null ? null : String.valueOf(payload));
        }
        return TaskResult.ok(String.valueOf(raw));
    }

    /**
     * 按内容哈希落盘（同一正文复用同一路径，命中引擎的编译缓存）。
     *
     * @param engine 引擎名
     * @param source 正文
     * @return 脚本文件
     */
    private static Path materialize(String engine, String source) {
        String key = engine + '\u0000' + source;
        Path cached = PATHS.get(key);
        if (cached != null && Files.isRegularFile(cached)) {
            return cached;
        }
        try {
            Path path = SCRIPT_DIR.resolve(hash(key) + "." + suffix(engine));
            if (!Files.isRegularFile(path)) {
                Files.writeString(path, source, StandardCharsets.UTF_8);
            }
            PATHS.put(key, path);
            return path;
        } catch (Exception error) {
            throw new IllegalStateException("脚本正文落盘失败: " + error.getMessage(), error);
        }
    }

    /**
     * 引擎默认文件后缀。
     *
     * @param engine 引擎名
     * @return 后缀
     */
    private static String suffix(String engine) {
        return switch (engine.toLowerCase(java.util.Locale.ROOT)) {
            case "groovy" -> "groovy";
            case "js", "javascript", "nashorn" -> "js";
            case "python", "py" -> "py";
            default -> "txt";
        };
    }

    /**
     * SHA-256 十六进制。
     *
     * @param text 文本
     * @return 摘要
     */
    private static String hash(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception error) {
            return Integer.toHexString(text.hashCode());
        }
    }

    /**
     * 创建脚本目录。
     *
     * @return 目录
     */
    private static Path createDir() {
        try {
            Path dir = Files.createTempDirectory("asynctask-script");
            dir.toFile().deleteOnExit();
            return dir;
        } catch (Exception error) {
            throw new IllegalStateException("无法创建脚本临时目录: " + error.getMessage(), error);
        }
    }
}
