package com.chua.datasource.support.jsonsql;

/**
 * JSON→SQL 协议校验失败异常。
 *
 * <p>不支持的语法、非法标识符、越权控制字段、语义歧义一律抛出本异常，
 * 不允许静默丢弃条件或把原始 JSON 片段拼进 SQL。</p>
 *
 * @author CH
 * @since 4.0.0.56
 */
public class JsonSqlException extends IllegalArgumentException {

    /**
     * 构造异常。
     *
     * @param message 可读原因
     */
    public JsonSqlException(String message) {
        super(message);
    }

    /**
     * 构造异常。
     *
     * @param message 可读原因
     * @param cause   原始异常
     */
    public JsonSqlException(String message, Throwable cause) {
        super(message, cause);
    }
}
