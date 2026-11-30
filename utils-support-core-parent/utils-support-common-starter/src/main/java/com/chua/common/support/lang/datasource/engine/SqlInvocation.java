package com.chua.common.support.lang.datasource.engine;

import com.chua.common.support.network.invoker.InvocationRequest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 数据访问引擎的直接式调用请求：只描述 SQL 原语，不做实体映射。
 *
 * <p>与引擎对象级方法的分工：本类覆盖 {@link Engine} 自己的语句级能力（执行 / 查询 / 单行 /
 * 计数 / 存在性）；实体与对象语义继续走引擎既有的 {@code insert} / {@code insertBatch} /
 * {@code getData} / {@code query(Class)}，不在本类里重复。</p>
 *
 * <p><b>使用示例：</b></p>
 * <pre>{@code
 * Engine engine = Engine.create("h2");
 * List<Map<String, Object>> rows = (List<Map<String, Object>>) engine.invoke(
 *         SqlInvocation.query("select * from t_user where age > ?", 18));
 * }</pre>
 *
 * @param type       调用类型，不能为 null
 * @param sql        语句文本，不能为空
 * @param parameters 绑定参数，非 null（无参时为空列表）
 * @author CH
 * @since 4.0.0.56
 * @see Engine#invoke(InvocationRequest)
 */
public record SqlInvocation(Type type, String sql, List<Object> parameters) implements InvocationRequest {

    /**
     * 规整入参：类型与语句必填，参数做防御性拷贝（允许 null 元素，SQL 绑定值可能为 null）。
     *
     * @param type       调用类型
     * @param sql        语句文本
     * @param parameters 绑定参数
     */
    public SqlInvocation {
        Objects.requireNonNull(type, "调用类型不能为空");
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        parameters = parameters == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(parameters));
    }

    /**
     * 创建「执行写入语句」请求。
     *
     * @param sql    语句文本
     * @param params 绑定参数
     * @return 请求
     */
    public static SqlInvocation execute(String sql, Object... params) {
        return of(Type.EXECUTE, sql, params);
    }

    /**
     * 创建「查询多行」请求。
     *
     * @param sql    语句文本
     * @param params 绑定参数
     * @return 请求
     */
    public static SqlInvocation query(String sql, Object... params) {
        return of(Type.QUERY, sql, params);
    }

    /**
     * 创建「查询单行」请求。
     *
     * @param sql    语句文本
     * @param params 绑定参数
     * @return 请求
     */
    public static SqlInvocation queryOne(String sql, Object... params) {
        return of(Type.QUERY_ONE, sql, params);
    }

    /**
     * 创建「计数」请求。
     *
     * @param sql    语句文本
     * @param params 绑定参数
     * @return 请求
     */
    public static SqlInvocation count(String sql, Object... params) {
        return of(Type.COUNT, sql, params);
    }

    /**
     * 创建「存在性」请求。
     *
     * @param sql    语句文本
     * @param params 绑定参数
     * @return 请求
     */
    public static SqlInvocation exists(String sql, Object... params) {
        return of(Type.EXISTS, sql, params);
    }

    /**
     * 把可变参数转成绑定参数列表。
     *
     * @return 绑定参数数组
     */
    public Object[] parameterArray() {
        return parameters.toArray();
    }

    /**
     * 统一构造入口。
     *
     * @param type   调用类型
     * @param sql    语句文本
     * @param params 绑定参数
     * @return 请求
     */
    private static SqlInvocation of(Type type, String sql, Object... params) {
        return new SqlInvocation(type, sql, params == null ? List.of() : Arrays.asList(params));
    }

    /**
     * 调用类型。
     */
    public enum Type {

        /** 执行写入/DDL 语句，结果为受影响行数。 */
        EXECUTE,

        /** 查询多行，结果为 {@code List<Map<String, Object>>}。 */
        QUERY,

        /** 查询单行，结果为 {@code Map<String, Object>} 或 null。 */
        QUERY_ONE,

        /** 计数，结果为 {@code long}。 */
        COUNT,

        /** 存在性，结果为 {@code boolean}。 */
        EXISTS
    }
}
