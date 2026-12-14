package com.chua.datalake.support.collector.parser;

import com.chua.common.support.lang.json.Json;
import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.script.ScriptFlow;
import com.chua.datalake.support.spi.collection.RowParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * 脚本行解析器：脚本执行归 {@code ScriptProvider}，源码造对象归 {@code ScriptMarker}，
 * 本类只做「载荷 → 入参 → 结果归一」。
 *
 * <p>两模式（{@code parserMode} 配置）：</p>
 * <ul>
 *   <li>{@code script}（默认）：经 {@link ScriptFlow} 每轮执行脚本文件，
 *       返回值即行数据（与脚本采集器同口径）。入参表含
 *       {@code payload}（整包字节）/ {@code text}（整包文本）/ {@code lines}（按行文本）/
 *       {@code context}（采集上下文）。</li>
 *   <li>{@code bean}：经 {@link ScriptMarker} 把脚本源码只造一次实例并缓存，
 *       之后每轮调用其入口取行：{@link Supplier} / {@link Callable} /
 *       {@code collect|fetch|poll|rows|parse} 方法（带 {@code Map} 入参或无参）。</li>
 * </ul>
 *
 * <p>配置键（对应采集器 config 表）：{@code parserScript}（脚本路径或源码，
 * bean 模式下 .java 源码文件亦可）、{@code parserEngine}（缺省 {@code java}）、
 * {@code parserMode}（{@code script}/{@code bean}，{@code glue} 同 bean）。
 * 结果归一与脚本采集器同口径：Map 单行、集合逐元素、像 JSON 的文本展开、其余包 {@code value}；
 * 脚本异常原样上抛，由采集器计失败并留痕，不静默回落。</p>
 *
 * <p>SPI 别名：{@code script}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("script")
public class ScriptRowParser implements RowParser {

    /**
     * 默认脚本引擎。
     */
    public static final String DEFAULT_ENGINE = "java";

    /**
     * 默认模式：纯脚本每轮执行。
     */
    public static final String MODE_SCRIPT = "script";

    /**
     * bean 模式：脚本只造一次实例。
     */
    public static final String MODE_BEAN = "bean";

    private volatile String scriptPath;

    private volatile String engine = DEFAULT_ENGINE;

    private volatile String mode = MODE_SCRIPT;

    private volatile ScriptFlow flow;

    private volatile Object bean;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public ScriptRowParser() {
    }

    @Override
    public String name() {
        return "script";
    }

    @Override
    public void configure(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return;
        }
        String text = textOf(config, "parserScript");
        if (text == null) {
            text = textOf(config, "parserPath");
        }
        if (text == null) {
            text = textOf(config, "script");
        }
        if (text != null) {
            scriptPath = text;
        }
        text = textOf(config, "parserEngine");
        if (text == null) {
            text = textOf(config, "engine");
        }
        if (text != null) {
            engine = text;
        }
        text = textOf(config, "parserMode");
        if (text == null) {
            text = textOf(config, "mode");
        }
        if (text != null) {
            mode = normalizeMode(text);
        }
    }

    /**
     * 归一模式：{@code glue}/{@code bean} → bean，其它 → script。
     *
     * @param value 配置值
     * @return 归一后的模式
     */
    public static String normalizeMode(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return (MODE_BEAN.equals(normalized) || "glue".equals(normalized)) ? MODE_BEAN : MODE_SCRIPT;
    }

    @Override
    public List<Map<String, Object>> parseLines(List<String> lines, Map<String, Object> context) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("lines", lines == null ? List.of() : lines);
        input.put("text", lines == null ? "" : String.join("\n", lines));
        input.put("input", input);
        input.put("context", context == null ? Map.of() : context);
        return toRows(execute(input));
    }

    @Override
    public List<Map<String, Object>> parseWhole(byte[] payload, Map<String, Object> context) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("payload", payload);
        input.put("text", payload == null ? "" : new String(payload, StandardCharsets.UTF_8));
        input.put("input", input);
        input.put("context", context == null ? Map.of() : context);
        return toRows(execute(input));
    }

    /**
     * 执行脚本（script 模式每轮跑文件；bean 模式首次造实例后调入口）。
     *
     * @param input 入参表
     * @return 脚本返回值（原始对象，交给 {@link #toRows(Object)} 归一）
     */
    private Object execute(Map<String, Object> input) {
        if (scriptPath == null || scriptPath.isBlank()) {
            throw new IllegalStateException("脚本行解析器缺少 parserScript 配置");
        }
        if (MODE_BEAN.equals(mode)) {
            return invokeBean(bean(), input);
        }
        return openFlow(engine).execute(Path.of(scriptPath), input);
    }

    /**
     * bean 模式取实例：经 ScriptMarker 把源码只造一次并缓存。
     *
     * @return bean 实例
     */
    private Object bean() {
        Object current = bean;
        if (current != null) {
            return current;
        }
        ScriptMarker marker = ServiceProvider.of(ScriptMarker.class).getExtension(engine);
        if (marker == null) {
            String lower = engine == null ? null : engine.trim().toLowerCase(Locale.ROOT);
            if (lower != null && !lower.equals(engine)) {
                marker = ServiceProvider.of(ScriptMarker.class).getExtension(lower);
            }
        }
        if (marker == null) {
            throw new IllegalStateException("未找到脚本标记器: " + engine
                    + "（请检查 ScriptMarker SPI 索引或改用 script 模式）");
        }
        String source = readScriptSource();
        Object created = marker.createObject(source);
        if (created == null) {
            throw new IllegalStateException("脚本 bean 创建失败: engine=" + marker
                    + ", script=" + scriptPath);
        }
        bean = created;
        return created;
    }

    /**
     * 读取脚本源码：配置值能解析成现有文件路径时读文件内容，否则把配置值本身当内联源码
     * （含 Groovy 闭包记号的内联写法不会被路径校验拦下）。
     *
     * @return 源码文本
     */
    private String readScriptSource() {
        try {
            Path path = Path.of(scriptPath);
            if (Files.isRegularFile(path)) {
                return Files.readString(path, StandardCharsets.UTF_8);
            }
        } catch (RuntimeException | IOException ignored) {
            // 不是现成文件路径时按内联源码处理
        }
        return scriptPath;
    }

    /**
     * 调用 bean 取数入口：Supplier / Callable / collect|fetch|poll|rows|parse。
     *
     * @param target bean 实例
     * @param input  入参表
     * @return 取数结果
     */
    private static Object invokeBean(Object target, Map<String, Object> input) {
        if (target instanceof Supplier<?> supplier) {
            return supplier.get();
        }
        if (target instanceof Callable<?> callable) {
            try {
                return callable.call();
            } catch (Exception e) {
                throw new IllegalStateException("脚本 bean 取数失败: " + e.getMessage(), e);
            }
        }
        // Groovy 闭包本身不是 Callable：反射调其 call(Map) 入口（闭包记号内联写法走这里）
        if (target.getClass().getName().contains("Closure")) {
            java.lang.reflect.Method call = ReflectUtils.findMethod(target.getClass(), "call", Map.class);
            if (call != null) {
                ReflectUtils.setAccessibleAccessible(call);
                try {
                    return call.invoke(target, input);
                } catch (Exception e) {
                    throw new IllegalStateException("脚本 bean 闭包调用失败: " + e.getMessage(), e);
                }
            }
        }
        for (String name : new String[]{"collect", "fetch", "poll", "rows", "parse"}) {
            java.lang.reflect.Method method = ReflectUtils.findMethod(target.getClass(), name, Map.class);
            if (method == null) {
                method = ReflectUtils.findMethod(target.getClass(), name);
            }
            if (method == null) {
                continue;
            }
            ReflectUtils.setAccessibleAccessible(method);
            try {
                return method.getParameterCount() == 1
                        ? method.invoke(target, input)
                        : method.invoke(target);
            } catch (Exception e) {
                throw new IllegalStateException("脚本 bean 方法 " + name + " 调用失败: " + e.getMessage(), e);
            }
        }
        throw new IllegalStateException("脚本 bean 模式要求脚本返回 Supplier/Callable 或提供 "
                + "collect/fetch/poll/rows/parse 方法，实际类型: " + target.getClass().getName());
    }

    /**
     * 打开脚本引擎：按原样取名，取不到再按小写重试（与脚本采集器同口径）。
     *
     * @param engineName 引擎名
     * @return 脚本流程
     */
    private static ScriptFlow openFlow(String engineName) {
        try {
            return ScriptFlow.of(engineName);
        } catch (RuntimeException original) {
            String lower = engineName == null ? null : engineName.trim().toLowerCase(Locale.ROOT);
            if (lower != null && !lower.equals(engineName)) {
                try {
                    return ScriptFlow.of(lower);
                } catch (RuntimeException ignored) {
                    // 回落到原始异常，保留调用方看到的引擎名
                }
            }
            throw original;
        }
    }

    /**
     * 把脚本返回值转成行列表（与脚本采集器同口径）。
     *
     * @param result 脚本返回值
     * @return 行列表（不可变）
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> toRows(Object result) {
        if (result == null) {
            return List.of();
        }
        if (result instanceof Map<?, ?> map) {
            return List.of(new LinkedHashMap<>((Map<String, Object>) map));
        }
        if (result instanceof Collection<?> collection) {
            List<Map<String, Object>> rows = new ArrayList<>(collection.size());
            for (Object item : collection) {
                if (item instanceof Map<?, ?> map) {
                    rows.add(new LinkedHashMap<>((Map<String, Object>) map));
                } else if (item != null) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("value", item);
                    rows.add(row);
                }
            }
            return rows;
        }
        String text = String.valueOf(result).trim();
        if (text.isEmpty()) {
            return List.of();
        }
        if (text.startsWith("[")) {
            List<Map<String, Object>> rows = parseList(text);
            if (!rows.isEmpty()) {
                return rows;
            }
        } else if (text.startsWith("{")) {
            Map<String, Object> row = parseMap(text);
            if (row != null) {
                return List.of(row);
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", text);
        return List.of(row);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseList(String text) {
        try {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) (List<?>) Json.fromJsonToList(text, Map.class);
            return rows == null ? List.of() : rows;
        } catch (Throwable e) {
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseMap(String text) {
        try {
            return (Map<String, Object>) Json.fromJson(text, Map.class);
        } catch (Throwable e) {
            return null;
        }
    }

    private static String textOf(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}
