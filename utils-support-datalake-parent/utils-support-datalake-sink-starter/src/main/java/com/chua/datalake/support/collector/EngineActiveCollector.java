package com.chua.datalake.support.collector;

import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.spi.annotations.Spi;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Engine 主动采集器：周期执行 {@code querySql} 把结果行投递给管线。
 *
 * <p>引擎按 {@code engineType}（缺省 {@code jdbc}）经 {@code Engine.create} 取实例，
 * 不在采集器里拼数据源参数；需要多数据源的引擎由宿主在创建后经实现类 setter 注入，
 * 服务化配置只表达 {@code sql} 与间隔。</p>
 *
 * <pre>{@code
 * {"type":"engine","kind":"active","sources":["orders-db"],"config":{
 *   "sql":"select * from orders where updated_at > ?","engineType":"jdbc"}}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Slf4j
@Spi("engine")
public class EngineActiveCollector extends AbstractPollingCollector {

    /**
     * 协议名。
     */
    public static final String PROTOCOL = "ENGINE";

    private volatile String engineType = "jdbc";

    private volatile String sql;

    /**
     * 宿主按需注入的引擎实例（优先于 SPI 创建）。
     */
    private volatile Engine engine;

    /**
     * 无参构造（SPI 反射实例化用）。
     */
    public EngineActiveCollector() {
    }

    /**
     * 注入引擎实例（宿主已装配多数据源时用）。
     *
     * @param engine 引擎实例
     * @return 当前采集器
     */
    public EngineActiveCollector withEngine(Engine engine) {
        this.engine = engine;
        return this;
    }

    @Override
    public String protocol() {
        return PROTOCOL;
    }

    @Override
    public int defaultPort() {
        return 0;
    }

    @Override
    void validateConfig() {
        if (blank(sql)) {
            throw new IllegalStateException("Engine 采集器缺少 sql 配置");
        }
    }

    @Override
    void applyConfig(Map<String, Object> config) {
        String text = textOf(config, "engineType");
        if (text == null) {
            text = textOf(config, "engine");
        }
        if (text != null) {
            engineType = text;
        }
        text = textOf(config, "sql");
        if (text == null) {
            text = textOf(config, "query");
        }
        if (text != null) {
            sql = text;
        }
    }

    @Override
    Map<String, Object> extraStatus() {
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("engineType", engineType);
        extra.put("sql", sql);
        extra.put("engineClass", engine == null ? null : engine.getClass().getName());
        return extra;
    }

    /**
     * 取/建引擎实例（懒建，失败抛可读异常）。
     *
     * @return 引擎实例
     */
    Engine requireEngine() {
        Engine current = engine;
        if (current != null) {
            return current;
        }
        Engine created = Engine.create(engineType);
        if (created == null) {
            throw new IllegalStateException("未注册的引擎类型: " + engineType
                    + "，请检查引擎 SPI 索引或由宿主注入 Engine 实例");
        }
        engine = created;
        return created;
    }

    @Override
    List<Map<String, Object>> fetch(Map<String, Object> context) {
        Engine current = requireEngine();
        List<Map<String, Object>> rows = current.querySql(sql);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            result.add(row == null ? Map.of() : new LinkedHashMap<>(row));
        }
        return result;
    }
}
