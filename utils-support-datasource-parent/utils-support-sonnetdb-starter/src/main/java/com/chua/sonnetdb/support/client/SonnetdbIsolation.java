package com.chua.sonnetdb.support.client;

import com.chua.common.support.utils.StringUtils;

/**
 * SonnetDB 轻事务隔离级别（服务端只接受这两种）。
 *
 * <p>缺省 {@link #READ_COMMITTED}；{@link #SERIALIZABLE} 是「表级首次读的乐观提交校验」，
 * 冲突返回 {@code table_serialization_conflict}，调用方需从 BEGIN 重新读取并重试。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum SonnetdbIsolation {

    /**
     * 读已提交（服务端缺省）
     */
    READ_COMMITTED("read_committed"),

    /**
     * 串行化（乐观提交校验）
     */
    SERIALIZABLE("serializable");

    /**
     * 线上取值
     */
    private final String wireValue;

    /**
     * 构造。
     *
     * @param wireValue 线上取值
     */
    SonnetdbIsolation(String wireValue) {
        this.wireValue = wireValue;
    }

    /**
     * 线上取值（{@code X-SonnetDB-Isolation-Level} 头与响应字段共用）。
     *
     * @return 线上取值
     */
    public String wire() {
        return wireValue;
    }

    /**
     * 按线上取值解析；未知/空值回落 {@link #READ_COMMITTED}（服务端同样按缺省处理）。
     *
     * @param wireValue 线上取值
     * @return 隔离级别
     */
    public static SonnetdbIsolation from(String wireValue) {
        if (StringUtils.isBlank(wireValue)) {
            return READ_COMMITTED;
        }
        return SERIALIZABLE.wireValue.equalsIgnoreCase(wireValue.trim())
                ? SERIALIZABLE : READ_COMMITTED;
    }
}
