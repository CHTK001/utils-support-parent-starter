package com.chua.mongodb.support.query;

import com.chua.common.support.spi.annotations.Spi;

/**
 * MongoDB 只读查询解析门户。
 *
 * <p>该契约描述 Mongo Shell 只读查询而非 SQL：find/findOne/count/countDocuments 与
 * aggregate 管道保留 Mongo 原生 JSON/BSON 语义。写方法不进入门户白名单。</p>
 */
@Spi(MongoQueryConnector.SPI_NAME)
public interface MongoQueryConnector {

    /** MongoDB 默认扩展名。 */
    String SPI_NAME = "mongodb";

    /**
     * 解析只读 Mongo Shell 表达式。
     *
     * @param expression shell 查询
     * @return 结构化查询
     */
    MongoQueryStatement parse(String expression);

    /**
     * 校验聚合管道并返回其结构化阶段列表。
     *
     * @param pipeline shell 聚合管道文本
     * @return 不可变阶段列表；每次调用的 Document 都与其它调用隔离
     */
    java.util.List<org.bson.Document> pipeline(String pipeline);

    /**
     * 校验聚合管道结构合法且不包含写阶段。等价于调用 {@link #pipeline(String)} 并丢弃结果。
     *
     * @param pipeline shell 聚合管道文本
     */
    void validatePipeline(String pipeline);
}
