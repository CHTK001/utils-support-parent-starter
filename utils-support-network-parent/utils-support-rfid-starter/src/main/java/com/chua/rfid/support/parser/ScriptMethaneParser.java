package com.chua.rfid.support.parser;

import com.chua.common.support.lang.script.marker.ScriptMarker;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.task.script.ScriptFlow;
import com.chua.rfid.support.MethaneParser;
import com.chua.rfid.support.RfidException;
import com.chua.rfid.support.model.MethaneReading;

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
 * 脚本甲烷解析器：寄存器值与上报帧都过脚本，脚本执行归 {@code ScriptProvider}，
 * 源码造对象归 {@code ScriptMarker}（与行解析脚本解析器同口径）。
 *
 * <p>两模式（{@code parserMode} 配置）：{@code script} 每轮经 {@link ScriptFlow}
 * 执行脚本文件；{@code bean} 经 {@link ScriptMarker} 把源码只造一次实例后调入口
 * （{@link Supplier}/{@link Callable}/{@code collect|fetch|poll|rows|parse}）。</p>
 *
 * <p>入参表：寄存器通道含 {@code registers}（int[] 原值）/ {@code deviceId} /
 * {@code context}；帧通道含 {@code payload}（整帧字节）/ {@code text}（UTF-8 文本）/
 * {@code context}。返回值归一为 {@link MethaneReading}：
 * 脚本直接返回读数对象、Map（{@code ch4Ppm/tempC/humidityRh/deviceId}）、
 * 集合逐元素或以上形态的 JSON 文本均可；脚本异常原样上抛为 {@link RfidException}。</p>
 *
 * <p>寄存器通道口径：起始/个数仍由本解析器声明（缺省读 0 起 7 个，覆盖说明书三项），
 * 脚本只做值归一，不搬运通道。</p>
 *
 * <p>SPI 别名：{@code script}。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("script")
public class ScriptMethaneParser implements MethaneParser {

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

    /**
     * 默认寄存器起始（说明书 0000H 湿度起）。
     */
    public static final int DEFAULT_REGISTER_START = 0x0000;

    /**
     * 默认寄存器个数（覆盖 0000H~0006H）。
     */
    public static final int DEFAULT_REGISTER_COUNT = 7;

    private volatile String scriptPath;

    private volatile String engine = DEFAULT_ENGINE;

    private volatile String mode = MODE_SCRIPT;

    private volatile int registerStart = DEFAULT_REGISTER_START;

    private volatile int registerCount = DEFAULT_REGISTER_COUNT;

    private volatile ScriptFlow flow;

    private volatile Object bean;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public ScriptMethaneParser() {
    }

    @Override
    public String name() {
        return "script";
    }

    @Override
    public boolean registerBased() {
        return true;
    }

    @Override
    public int registerStart() {
        return registerStart;
    }

    @Override
    public int registerCount() {
        return registerCount;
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
        Integer num = intOf(config, "registerStart");
        if (num != null && num >= 0) {
            registerStart = num;
        }
        num = intOf(config, "registerCount");
        if (num != null && num > 0) {
            registerCount = num;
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
    public MethaneReading parseRegisters(int[] registers, String deviceId, Map<String, Object> context) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("registers", registers);
        input.put("deviceId", deviceId);
        input.put("input", input);
        input.put("context", context == null ? Map.of() : context);
        List<MethaneReading> readings = toReadings(execute(input));
        if (readings.isEmpty()) {
            throw new RfidException("脚本甲烷解析返回空读数（寄存器通道）");
        }
        return readings.get(0);
    }

    @Override
    public List<MethaneReading> parseFrame(byte[] frame, Map<String, Object> context) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("payload", frame);
        input.put("text", frame == null ? "" : new String(frame, StandardCharsets.UTF_8));
        input.put("input", input);
        input.put("context", context == null ? Map.of() : context);
        return toReadings(execute(input));
    }

    /**
     * 执行脚本（script 模式每轮跑文件；bean 模式首次造实例后调入口）。
     *
     * @param input 入参表
     * @return 脚本返回值（原始对象，交给 {@link #toReadings(Object)} 归一）
     */
    private Object execute(Map<String, Object> input) {
        if (scriptPath == null || scriptPath.isBlank()) {
            throw new RfidException("脚本甲烷解析器缺少 parserScript 配置");
        }
        if (MODE_BEAN.equals(mode)) {
            return invokeBean(bean(), input);
        }
        try {
            return openFlow(engine).execute(Path.of(scriptPath), input);
        } catch (RuntimeException e) {
            throw new RfidException("脚本甲烷解析执行失败: " + e.getMessage(), e);
        }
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
            throw new RfidException("未找到脚本标记器: " + engine
                    + "（请检查 ScriptMarker SPI 索引或改用 script 模式）");
        }
        String source = readScriptSource();
        Object created = marker.createObject(source);
        if (created == null) {
            throw new RfidException("脚本 bean 创建失败: engine=" + engine + ", script=" + scriptPath);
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
        } catch (RuntimeException | java.io.IOException ignored) {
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
                throw new RfidException("脚本 bean 取数失败: " + e.getMessage(), e);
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
                    throw new RfidException("脚本 bean 闭包调用失败: " + e.getMessage(), e);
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
                throw new RfidException("脚本 bean 方法 " + name + " 调用失败: " + e.getMessage(), e);
            }
        }
        throw new RfidException("脚本 bean 模式要求脚本返回 Supplier/Callable 或提供 "
                + "collect/fetch/poll/rows/parse 方法，实际类型: " + target.getClass().getName());
    }

    /**
     * 打开脚本引擎：按原样取名，取不到再按小写重试。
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
                    // 回落到原始异常
                }
            }
            throw original;
        }
    }

    /**
     * 把脚本返回值归一为读数列表。
     *
     * @param result 脚本返回值
     * @return 读数列表
     */
    @SuppressWarnings("unchecked")
    static List<MethaneReading> toReadings(Object result) {
        if (result == null) {
            return List.of();
        }
        if (result instanceof MethaneReading reading) {
            return List.of(reading);
        }
        if (result instanceof Map<?, ?> map) {
            return List.of(toReading((Map<String, Object>) map));
        }
        if (result instanceof Collection<?> collection) {
            List<MethaneReading> readings = new ArrayList<>(collection.size());
            for (Object item : collection) {
                if (item instanceof MethaneReading reading) {
                    readings.add(reading);
                } else if (item instanceof Map<?, ?> map) {
                    readings.add(toReading((Map<String, Object>) map));
                }
            }
            return readings;
        }
        String text = String.valueOf(result).trim();
        if (text.isEmpty()) {
            return List.of();
        }
        if (text.startsWith("{")) {
            Map<String, Object> map = parseMap(text);
            return map == null ? List.of() : List.of(toReading(map));
        }
        if (text.startsWith("[")) {
            List<Map<String, Object>> rows = parseList(text);
            List<MethaneReading> readings = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                readings.add(toReading(row));
            }
            return readings;
        }
        throw new RfidException("脚本甲烷解析返回值不可归一: " + text);
    }

    /**
     * 行 Map → 读数（键名与 {@link MethaneReading#toRow()} 同口径，容忍下划线变体）。
     *
     * @param row 行 Map
     * @return 读数
     */
    static MethaneReading toReading(Map<String, Object> row) {
        if (row == null || row.isEmpty()) {
            throw new RfidException("脚本甲烷解析返回空行");
        }
        String deviceId = firstText(row, "deviceId", "_methane_device", "device_id");
        Double ch4 = firstDouble(row, "ch4Ppm", "ch4_ppm", "ch4");
        Double temp = firstDouble(row, "tempC", "temp_c", "temperature");
        Double humidity = firstDouble(row, "humidityRh", "humidity_rh", "humidity");
        long timestamp = row.get("timestamp") instanceof Number number
                ? number.longValue() : System.currentTimeMillis();
        return new MethaneReading(deviceId, ch4, temp, humidity, timestamp);
    }

    private static String firstText(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            Object value = row.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    private static Double firstDouble(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            Object value = row.get(key);
            if (value instanceof Number number) {
                return number.doubleValue();
            }
            if (value != null) {
                try {
                    return Double.parseDouble(String.valueOf(value).trim());
                } catch (NumberFormatException ignored) {
                    // 试下一个别名
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseMap(String text) {
        try {
            return (Map<String, Object>) com.chua.common.support.lang.json.Json.fromJson(text, Map.class);
        } catch (Throwable e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseList(String text) {
        try {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) (List<?>)
                    com.chua.common.support.lang.json.Json.fromJsonToList(text, Map.class);
            return rows == null ? List.of() : rows;
        } catch (Throwable e) {
            return List.of();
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

    private static Integer intOf(Map<String, Object> config, String key) {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
