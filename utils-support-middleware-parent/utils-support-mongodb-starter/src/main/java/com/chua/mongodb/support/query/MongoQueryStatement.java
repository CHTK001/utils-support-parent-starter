package com.chua.mongodb.support.query;

import org.bson.Document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * MongoDB 只读查询的结构化语句。
 *
 * @param collection 集合名
 * @param method 方法名（小写）
 * @param filter 查询条件 BSON 文档；aggregate 时为空文档
 * @param projection find 投影 BSON 文档
 * @param pipeline aggregate 阶段；仅 aggregate 查询使用
 * @param limit 显式行数上限，未指定为 null
 * @param skip 跳过行数
 * @param sort 排序 BSON 文档
 */
public record MongoQueryStatement(String collection, String method, Document filter,
                                  Document projection, List<Document> pipeline,
                                  Integer limit, int skip, Document sort) {

    private static final Set<String> READ_METHODS = Set.of(
            "find", "findone", "count", "countdocuments", "aggregate");

    /**
     * 归一化查询标量并隔离可变 BSON 阶段，避免语句对象持有调用方可变集合。
     */
    public MongoQueryStatement {
        collection = requiredText(collection, "Mongo 集合名不能为空");
        method = requiredText(method, "Mongo 查询方法不能为空").toLowerCase(Locale.ROOT);
        if (!READ_METHODS.contains(method)) {
            throw new IllegalArgumentException("Mongo 查询方法不在只读白名单中: " + method);
        }
        filter = copyDocument(filter);
        projection = copyDocument(projection);
        sort = copyDocument(sort);
        if (limit != null && limit < 0) {
            throw new IllegalArgumentException("Mongo 查询 limit 需为非负整数");
        }
        if (skip < 0) {
            throw new IllegalArgumentException("Mongo 查询 skip 需为非负整数");
        }
        pipeline = immutableStages(pipeline);
        if (!"aggregate".equals(method) && !pipeline.isEmpty()) {
            throw new IllegalArgumentException("只有 aggregate 查询可以包含 pipeline");
        }
    }

    /**
     * 返回深拷贝后的不可变阶段列表；BSON Document 本身可变，不能把内部实例直接暴露。
     *
     * @return 调用方独占的 aggregate 阶段
     */
    @Override
    public List<Document> pipeline() {
        return immutableStages(pipeline);
    }

    @Override
    public Document filter() {
        return copyDocument(filter);
    }

    @Override
    public Document projection() {
        return copyDocument(projection);
    }

    @Override
    public Document sort() {
        return copyDocument(sort);
    }

    private static List<Document> immutableStages(List<Document> stages) {
        if (stages == null || stages.isEmpty()) {
            return List.of();
        }
        List<Document> copy = new ArrayList<>(stages.size());
        for (Document stage : stages) {
            if (stage == null) {
                throw new IllegalArgumentException("Mongo aggregate 阶段不能为 null");
            }
            copy.add(copyDocument(stage));
        }
        return Collections.unmodifiableList(copy);
    }

    private static Document copyDocument(Document document) {
        if (document == null || document.isEmpty()) {
            return new Document();
        }
        return (Document) copyValue(document);
    }

    private static Object copyValue(Object value) {
        if (value instanceof Document document) {
            Map<String, Object> copy = new LinkedHashMap<>();
            document.forEach((key, nested) -> copy.put(key, copyValue(nested)));
            return new Document(copy);
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            map.forEach((key, nested) -> copy.put(key, copyValue(nested)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object nested : list) {
                copy.add(copyValue(nested));
            }
            return Collections.unmodifiableList(copy);
        }
        if (value instanceof byte[] bytes) {
            return bytes.clone();
        }
        if (value instanceof java.util.Date date) {
            return new java.util.Date(date.getTime());
        }
        return value;
    }

    private static String requiredText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

}
