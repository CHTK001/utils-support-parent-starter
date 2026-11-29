package com.chua.datasource.support.engine;

import java.util.List;
import java.util.Map;

/**
 * 单次分片数据源转换的不可变配置，不暴露分片引擎实现类型。
 *
 * @param autoDiscover 是否发现未显式配置的物理表
 * @param algorithms 算法配置
 * @param tables 分表配置
 * @param databases 分库配置
 * @author CH
 * @since 4.0.0.51
 */
public record ShardingConversionOptions(boolean autoDiscover, List<Algorithm> algorithms,
                                        List<Table> tables, List<Database> databases) {

    /** DataSourceEnvironment.properties 中的配置键。 */
    public static final String PROPERTY = "sharding.options";

    /** 对调用方传入的集合做防御性拷贝。 */
    public ShardingConversionOptions {
        algorithms = List.copyOf(algorithms);
        tables = List.copyOf(tables);
        databases = List.copyOf(databases);
    }

    /**
     * 算法配置。
     * @param name 算法名
     * @param type 算法类型
     * @param properties 算法属性
     */
    public record Algorithm(String name, String type, Map<String, String> properties) {
        /** 复制算法属性，避免转换期间被调用方修改。 */
        public Algorithm {
            properties = Map.copyOf(properties);
        }
    }

    /**
     * 分表配置。
     * @param prefix 逻辑表前缀
     * @param column 分片列
     * @param count 物理表数
     * @param algorithm 算法名
     */
    public record Table(String prefix, String column, int count, String algorithm) { }

    /**
     * 分库配置。
     * @param prefix 逻辑表前缀
     * @param column 分片列
     * @param count 分库数
     * @param algorithm 算法名
     */
    public record Database(String prefix, String column, int count, String algorithm) { }
}
