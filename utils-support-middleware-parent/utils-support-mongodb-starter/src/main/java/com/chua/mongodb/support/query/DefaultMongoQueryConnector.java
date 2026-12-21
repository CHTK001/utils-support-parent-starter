package com.chua.mongodb.support.query;

import com.chua.mongodb.support.manage.MongoShell;
import com.chua.common.support.spi.annotations.Spi;
import org.bson.Document;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** MongoDB 只读 Shell 查询解析实现。 */
@Spi(MongoQueryConnector.SPI_NAME)
public final class DefaultMongoQueryConnector implements MongoQueryConnector {

    private static final Set<String> WRITE_STAGES = Set.of("$out", "$merge");

    @Override
    public MongoQueryStatement parse(String expression) {
        MongoShell.Query query = MongoShell.parse(expression);
        List<Document> stages = "aggregate".equals(query.method()) ? pipeline(query.pipeline()) : List.of();
        return new MongoQueryStatement(query.collection(), query.method(), document(query.filter()),
                document(query.projection()), stages, query.limit(), query.skip(), document(query.sort()));
    }

    @Override
    public List<Document> pipeline(String pipeline) {
        try {
            Document wrapper = Document.parse("{\"pipeline\":" + MongoShell.normalizeJson(pipeline) + "}");
            Object raw = wrapper.get("pipeline");
            if (!(raw instanceof List<?> list)) {
                throw new IllegalArgumentException("aggregate 参数需为阶段数组，如 [{$match:{...}}]");
            }
            List<Document> stages = new ArrayList<>(list.size());
            for (Object stage : list) {
                if (!(stage instanceof Document document)) {
                    throw new IllegalArgumentException("aggregate 阶段需为对象: " + stage);
                }
                if (document.size() != 1) {
                    throw new IllegalArgumentException("aggregate 每个阶段必须且只能包含一个操作符");
                }
                String operator = document.keySet().iterator().next();
                if (WRITE_STAGES.contains(operator)) {
                    throw new IllegalArgumentException("aggregate 不支持写阶段 " + operator + "：管理面只读");
                }
                stages.add(document);
            }
            return List.copyOf(stages);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            String reason = e.getMessage();
            if (reason == null || reason.isBlank()) {
                reason = e.getClass().getSimpleName();
            }
            throw new IllegalArgumentException("aggregate 管道格式无效: " + reason, e);
        }
    }

    @Override
    public void validatePipeline(String pipeline) {
        pipeline(pipeline);
    }

    private static Document document(String value) {
        return Document.parse(MongoShell.normalizeJson(value));
    }
}
