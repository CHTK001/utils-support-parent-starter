package com.chua.elasticsearch.support.transfer;

import com.chua.common.support.lang.ast.BTreeNode;
import com.chua.common.support.lang.ast.parser.SqlExpressionParser;
import com.chua.common.support.lang.datasource.transfer.JsonText;
import com.chua.common.support.lang.datasource.transfer.SqlTransferCapability;
import com.chua.common.support.lang.datasource.transfer.SqlTransferConnector;
import com.chua.common.support.lang.datasource.transfer.SqlTransferResult;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import com.chua.common.support.spi.annotations.Spi;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TermsQueryField;
import co.elastic.clients.json.JsonData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SQL ↔ Elasticsearch Query DSL 转换器。
 *
 * <p>ES 没有单一「查询语言」：检索是搜索请求体 JSON，写入是 bulk NDJSON，
 * 条件更新/删除是 {@code _update_by_query} / {@code _delete_by_query} 的请求体。
 * 本转换器按语句类型输出对应形态：</p>
 * <ul>
 *   <li>SELECT — {@code {"query":…,"sort":[…],"from":0,"size":10,"_source":[…]}；</li>
 *   <li>SELECT 聚合 — {@code {"size":0,"aggs":{…terms + value_count/sum/avg/min/max…}}；</li>
 *   <li>INSERT — bulk NDJSON（每行 {@code {"index":{"_index":"表"}}} + 一行文档）；</li>
 *   <li>UPDATE — {@code {"query":…,"script":{"source":"ctx._source.a = params.a","params":{…}}}}；</li>
 *   <li>DELETE — {@code {"query":…}}。</li>
 * </ul>
 *
 * <p>聚合投影的 GROUP BY 列 → {@code terms} 分桶（多列嵌套），COUNT(*) → {@code value_count}，
 * SUM/AVG/MIN/MAX(列) → 同名指标；分组列排序 → {@code order:{"_key":…}}、聚合别名排序 →
 * 挂在包含它的最内层分桶。ES 没有可移植的 HAVING（需 bucket_selector 脚本），带 HAVING
 * 的查询显式拒绝；标量函数（如 {@code LOWER}）的投影与条件同样显式拒绝。</p>
 *
 * <p>无 LIMIT 的聚合查询以 {@code terms.size=1000} 作为「不限制」的近似（ES 的 terms 必须给
 * 分桶上限，默认只有 10），反向解析把它当作哨兵、不再回填 {@code LIMIT 1000}。</p>
 *
 * <p>条件映射：{@code =} → {@code term}，{@code IN} → {@code terms}，
 * {@code LIKE} → {@code wildcard}（{@code %} → {@code *}），{@code BETWEEN} → {@code range}，
 * {@code IS NULL} → {@code bool.must_not.exists}，逻辑组合 → {@code bool.must/should/must_not}。</p>
 *
 * <p>反向解析按请求体 key 判定语句类型：含 {@code script} 为 UPDATE、含
 * {@code aggs} 为 SELECT 聚合、含 {@code size/from/sort/_source} 为 SELECT、只有
 * {@code query} 为 DELETE；bulk NDJSON 为 INSERT。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("es")
public class ElasticsearchTransferConnector implements SqlTransferConnector {

    /**
     * 语言标识。
     */
    private static final String LANGUAGE = "es";

    /**
     * INDEX 动作行前缀。
     */
    private static final String BULK_INDEX = "{\"index\"";

    /**
     * GROUP BY 文本解析器（只认裸列）。
     */
    private final SqlExpressionParser sqlParser = new SqlExpressionParser();

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public SqlTransferCapability capability() {
        return SqlTransferCapability.all("写语句分别对应 bulk / _update_by_query / _delete_by_query 的请求体");
    }

    @Override
    public SqlTransferResult translate(SqlTransferStatement statement) {
        capability().check(statement);
        if (statement.hasGrouping() || statement.hasAggregates()) {
            return aggregate(statement);
        }
        if (statement.hasExpressions()) {
            throw new UnsupportedOperationException(
                    "ES 转换器不支持标量函数投影（仅支持 count/sum/avg/min/max 聚合与 GROUP BY，走 aggs）");
        }
        return switch (statement.type()) {
            case SELECT -> select(statement);
            case INSERT -> insert(statement);
            case UPDATE -> update(statement);
            case DELETE -> delete(statement);
        };
    }

    @Override
    @SuppressWarnings("unchecked")
    public SqlTransferStatement reverse(SqlTransferResult result) {
        String text = result.statement() == null ? "" : result.statement().trim();
        if (text.startsWith(BULK_INDEX)) {
            return reverseBulk(text);
        }
        Map<String, Object> body = JsonText.parseObject(text);
        if (body.containsKey("script")) {
            return reverseUpdate(body);
        }
        if (body.containsKey("aggs")) {
            return reverseAggregate(body);
        }
        if (body.containsKey("size") || body.containsKey("from")
                || body.containsKey("sort") || body.containsKey("_source")) {
            return reverseSelect(body);
        }
        if (body.containsKey("query")) {
            return SqlTransferStatement.delete("_", dslToTree(body.get("query")));
        }
        throw new IllegalArgumentException("无法识别的 ES 请求体: " + abbreviate(text));
    }

    // ==================== 正向 ====================

    /**
     * 生成 SELECT 聚合请求体（aggs + terms 分桶）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult aggregate(SqlTransferStatement statement) {
        if (statement.having() != null) {
            throw new UnsupportedOperationException(
                    "ES 聚合不支持 HAVING（需 bucket_selector 脚本），请先取回结果再过滤");
        }
        if (statement.selectAll()) {
            throw new UnsupportedOperationException("聚合查询必须显式列出投影列");
        }
        List<String> groupColumns = groupColumns(statement);
        Map<String, Object> metrics = new LinkedHashMap<>();
        for (int i = 0; i < statement.projections().size(); i++) {
            SqlTransferStatement.Projection projection = statement.projections().get(i);
            if (projection.isPlainColumn()) {
                String column = projection.expression().getOperator();
                if (!groupColumns.contains(column)) {
                    throw new UnsupportedOperationException(
                            "ES 聚合查询中非聚合列必须出现在 GROUP BY: " + column);
                }
                continue;
            }
            BTreeNode expression = projection.expression();
            if (expression.getType() != BTreeNode.Type.FUNCTION) {
                throw new UnsupportedOperationException("ES 聚合查询只支持列与聚合函数投影");
            }
            String alias = projection.alias() != null ? projection.alias()
                    : aggregateAlias(expression.getOperator(), i);
            metrics.put(alias, metric(expression));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (statement.hasWhere()) {
            body.put("query", treeToDsl(statement.where()));
        }
        body.put("size", 0);
        if (!statement.sorts().isEmpty() && groupColumns.isEmpty()) {
            throw new UnsupportedOperationException("ES 聚合无分组时排序没有可挂载的分桶");
        }
        // 排序按键挂到对应分组列那层（_key）或最内层分桶（聚合别名），
        // 反向解析才能按层还原；聚合别名的排序必须在包含它的最内层。
        Map<Integer, Map<String, Object>> orderByDepth = new LinkedHashMap<>();
        for (SqlTransferStatement.Sort sort : statement.sorts()) {
            int depth = groupColumns.indexOf(sort.column());
            int bucket = depth < 0 ? groupColumns.size() - 1 : depth;
            String key = depth >= 0 ? "_key" : sort.column();
            orderByDepth.computeIfAbsent(bucket, ignored -> new LinkedHashMap<>())
                    .put(key, sort.desc() ? "desc" : "asc");
        }
        int bucketSize = statement.limit() > 0 ? statement.limit() : 1000;
        Map<String, Object> aggs = metrics;
        for (int depth = groupColumns.size() - 1; depth >= 0; depth--) {
            Map<String, Object> terms = new LinkedHashMap<>();
            terms.put("field", field(groupColumns.get(depth)));
            terms.put("size", depth == 0 ? bucketSize : 1000);
            Map<String, Object> order = orderByDepth.get(depth);
            if (order != null) {
                terms.put("order", order);
            }
            Map<String, Object> bucket = new LinkedHashMap<>();
            bucket.put("terms", terms);
            bucket.put("aggs", aggs);
            Map<String, Object> outer = new LinkedHashMap<>();
            outer.put(groupColumns.get(depth), bucket);
            aggs = outer;
        }
        body.put("aggs", aggs);
        return SqlTransferResult.of(LANGUAGE, JsonText.write(body));
    }

    /**
     * 解析 GROUP BY 列名（只允许裸列）。
     *
     * @param statement 语句
     * @return 列名列表
     */
    private List<String> groupColumns(SqlTransferStatement statement) {
        List<String> columns = new ArrayList<>();
        for (String group : statement.groupBy()) {
            BTreeNode node = sqlParser.parse(group);
            if (node.getType() != BTreeNode.Type.COLUMN) {
                throw new UnsupportedOperationException("ES 的 GROUP BY 只支持列名: " + group);
            }
            columns.add(node.getOperator());
        }
        return columns;
    }

    /**
     * 渲染单个聚合指标（value_count / sum / avg / min / max）。
     *
     * @param expression 聚合函数节点
     * @return 指标映射
     */
    private Map<String, Object> metric(BTreeNode expression) {
        String name = expression.getOperator();
        if (!SqlTransferStatement.isAggregateName(name)) {
            throw new UnsupportedOperationException("ES 聚合查询不支持函数: " + name);
        }
        String reduce = name.toUpperCase(Locale.ROOT);
        List<BTreeNode> args = expression.getChildren();
        if ("COUNT".equals(reduce)) {
            return pair("value_count", pair("field", "_index"));
        }
        if (args.size() != 1 || args.get(0).getType() != BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("ES 的 " + reduce + " 需要单个列参数");
        }
        return pair(reduce.toLowerCase(Locale.ROOT), pair("field", args.get(0).getOperator()));
    }

    /**
     * 为无别名聚合派生别名。
     *
     * @param function 函数名
     * @param index    下标
     * @return 别名
     */
    private static String aggregateAlias(String function, int index) {
        return function.toLowerCase(Locale.ROOT) + "_" + index;
    }

    /**
     * 生成 SELECT 请求体。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult select(SqlTransferStatement statement) {
        Map<String, Object> body = new LinkedHashMap<>();
        BTreeNode where = statement.where();
        if (where != null) {
            body.put("query", treeToDsl(where));
        }
        if (!statement.sorts().isEmpty()) {
            List<Object> sorts = new ArrayList<>();
            for (SqlTransferStatement.Sort sort : statement.sorts()) {
                sorts.add(Map.of(sort.column(), Map.of("order", sort.desc() ? "desc" : "asc")));
            }
            body.put("sort", sorts);
        }
        if (statement.offset() > 0) {
            body.put("from", statement.offset());
        }
        if (statement.limit() > 0) {
            body.put("size", statement.limit());
        }
        if (!statement.selectAll() && !statement.columns().isEmpty()) {
            body.put("_source", statement.columns());
        }
        return SqlTransferResult.of(LANGUAGE, JsonText.write(body));
    }

    /**
     * 生成 INSERT bulk NDJSON。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult insert(SqlTransferStatement statement) {
        StringBuilder sb = new StringBuilder();
        for (List<Object> row : statement.rows()) {
            Map<String, Object> doc = new LinkedHashMap<>();
            for (int i = 0; i < statement.columns().size(); i++) {
                doc.put(statement.columns().get(i), row.get(i));
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(JsonText.write(Map.of("index", Map.of("_index", statement.table()))));
            sb.append('\n').append(JsonText.write(doc));
        }
        return SqlTransferResult.of(LANGUAGE, sb.toString());
    }

    /**
     * 生成 UPDATE（_update_by_query 请求体）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult update(SqlTransferStatement statement) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", treeToDsl(statement.where()));
        StringBuilder source = new StringBuilder();
        Map<String, Object> params = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : statement.values().entrySet()) {
            if (source.length() > 0) {
                source.append("; ");
            }
            source.append("ctx._source.").append(entry.getKey())
                    .append(" = params.").append(entry.getKey());
            params.put(entry.getKey(), entry.getValue());
        }
        body.put("script", Map.of("source", source.toString(), "params", params));
        return SqlTransferResult.of(LANGUAGE, JsonText.write(body));
    }

    /**
     * 生成 DELETE（_delete_by_query 请求体）。
     *
     * @param statement 语句
     * @return 转换结果
     */
    private SqlTransferResult delete(SqlTransferStatement statement) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (statement.hasWhere()) {
            body.put("query", treeToDsl(statement.where()));
        } else {
            body.put("query", Map.of("match_all", Map.of()));
        }
        return SqlTransferResult.of(LANGUAGE, JsonText.write(body));
    }

    /**
     * 表达式树转 Query DSL。
     *
     * @param node 表达式树
     * @return DSL 映射
     */
    public Map<String, Object> treeToDsl(BTreeNode node) {
        if (node == null) {
            return Map.of("match_all", Map.of());
        }
        return switch (node.getType()) {
            case LOGIC -> logic(node);
            case NOT -> bool("must_not", treeToDsl(node.getRight()));
            case COMPARE -> compare(node);
            case COLUMN -> Map.of("exists", Map.of("field", node.getOperator()));
            default -> throw new UnsupportedOperationException("ES 不支持的条件节点: " + node.getType());
        };
    }

    /**
     * 把同一份条件树转换成 Elasticsearch Java Client 的强类型 Query。
     *
     * <p>DSL 语义唯一保留在 {@link #treeToDsl(BTreeNode)}；本方法只负责把已经确定的
     * DSL 结构装配为 SDK 类型，供 {@code ElasticsearchEngine} 使用，避免 Engine 再维护
     * 一套操作符到 Query 的映射。</p>
     *
     * @param node 条件树
     * @return ES 强类型查询
     */
    @SuppressWarnings("unchecked")
    public Query toQuery(BTreeNode node) {
        return dslToQuery(treeToDsl(node));
    }

    /**
     * 把 DSL 映射递归装配为 SDK Query。
     *
     * @param dsl DSL 节点
     * @return Query
     */
    @SuppressWarnings("unchecked")
    private Query dslToQuery(Map<String, Object> dsl) {
        if (dsl.containsKey("match_all")) {
            return Query.of(query -> query.matchAll(matchAll -> matchAll));
        }
        if (dsl.containsKey("match_none")) {
            return Query.of(query -> query.matchNone(matchNone -> matchNone));
        }
        if (dsl.containsKey("bool")) {
            Map<String, Object> bool = (Map<String, Object>) dsl.get("bool");
            return Query.of(query -> query.bool(builder -> {
                addQueries(builder, "must", bool.get("must"), false);
                addQueries(builder, "should", bool.get("should"), false);
                addQueries(builder, "must_not", bool.get("must_not"), true);
                Object minimum = bool.get("minimum_should_match");
                if (minimum != null) {
                    builder.minimumShouldMatch(String.valueOf(minimum));
                }
                return builder;
            }));
        }
        if (dsl.containsKey("term")) {
            return termQuery((Map<String, Object>) dsl.get("term"));
        }
        if (dsl.containsKey("terms")) {
            return termsQuery((Map<String, Object>) dsl.get("terms"));
        }
        if (dsl.containsKey("range")) {
            return rangeQuery((Map<String, Object>) dsl.get("range"));
        }
        if (dsl.containsKey("wildcard")) {
            return wildcardQuery((Map<String, Object>) dsl.get("wildcard"));
        }
        if (dsl.containsKey("exists")) {
            Map<String, Object> exists = (Map<String, Object>) dsl.get("exists");
            return Query.of(query -> query.exists(builder -> builder.field(String.valueOf(exists.get("field")))));
        }
        throw new UnsupportedOperationException("无法装配 ES Query 节点: " + dsl.keySet());
    }

    /**
     * 添加 bool 子查询。
     *
     * @param builder  bool builder
     * @param key      must/should/must_not
     * @param value    子查询列表
     * @param negated  是否添加到 must_not
     */
    @SuppressWarnings("unchecked")
    private void addQueries(co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery.Builder builder,
                            String key, Object value, boolean negated) {
        if (!(value instanceof List<?> list)) {
            return;
        }
        for (Object item : list) {
            Query child = dslToQuery((Map<String, Object>) item);
            if (negated) {
                builder.mustNot(child);
            } else if ("should".equals(key)) {
                builder.should(child);
            } else {
                builder.must(child);
            }
        }
    }

    /**
     * 装配 term 查询。
     *
     * @param term term 映射
     * @return Query
     */
    private Query termQuery(Map<String, Object> term) {
        Map.Entry<String, Object> entry = term.entrySet().iterator().next();
        return Query.of(query -> query.term(builder -> builder.field(entry.getKey())
                .value(fieldValue(entry.getValue()))));
    }

    /**
     * 装配 terms 查询。
     *
     * @param terms terms 映射
     * @return Query
     */
    @SuppressWarnings("unchecked")
    private Query termsQuery(Map<String, Object> terms) {
        Map.Entry<String, Object> entry = terms.entrySet().iterator().next();
        List<?> values = entry.getValue() instanceof List<?> list ? list : List.of(entry.getValue());
        List<FieldValue> fieldValues = new ArrayList<>(values.size());
        for (Object value : values) {
            fieldValues.add(fieldValue(value));
        }
        return Query.of(query -> query.terms(builder -> builder.field(entry.getKey())
                .terms(TermsQueryField.of(fields -> fields.value(fieldValues)))));
    }

    /**
     * 装配 range 查询。
     *
     * @param range range 映射
     * @return Query
     */
    @SuppressWarnings("unchecked")
    private Query rangeQuery(Map<String, Object> range) {
        Map.Entry<String, Object> entry = range.entrySet().iterator().next();
        Map<String, Object> bounds = (Map<String, Object>) entry.getValue();
        return Query.of(query -> query.range(builder -> builder.untyped(value -> {
            value.field(entry.getKey());
            if (bounds.containsKey("gt")) {
                value.gt(JsonData.of(bounds.get("gt")));
            }
            if (bounds.containsKey("gte")) {
                value.gte(JsonData.of(bounds.get("gte")));
            }
            if (bounds.containsKey("lt")) {
                value.lt(JsonData.of(bounds.get("lt")));
            }
            if (bounds.containsKey("lte")) {
                value.lte(JsonData.of(bounds.get("lte")));
            }
            return value;
        })));
    }

    /**
     * 装配 wildcard 查询。
     *
     * @param wildcard wildcard 映射
     * @return Query
     */
    @SuppressWarnings("unchecked")
    private Query wildcardQuery(Map<String, Object> wildcard) {
        Map.Entry<String, Object> entry = wildcard.entrySet().iterator().next();
        Object value = entry.getValue() instanceof Map<?, ?> map
                ? map.get("value") : entry.getValue();
        return Query.of(query -> query.wildcard(builder -> builder.field(entry.getKey())
                .wildcard(String.valueOf(value))));
    }

    /**
     * 把 DSL 标量值转成官方 SDK 的 FieldValue。
     *
     * @param value 值
     * @return SDK 字段值
     */
    private FieldValue fieldValue(Object value) {
        if (value == null) {
            return FieldValue.NULL;
        }
        if (value instanceof String text) {
            return FieldValue.of(text);
        }
        if (value instanceof Boolean bool) {
            return FieldValue.of(bool);
        }
        if (value instanceof Integer number) {
            return FieldValue.of(number.longValue());
        }
        if (value instanceof Short number) {
            return FieldValue.of(number.longValue());
        }
        if (value instanceof Byte number) {
            return FieldValue.of(number.longValue());
        }
        if (value instanceof Long number) {
            return FieldValue.of(number);
        }
        if (value instanceof Float number) {
            return FieldValue.of(number.doubleValue());
        }
        if (value instanceof Double number) {
            return FieldValue.of(number);
        }
        return FieldValue.of(String.valueOf(value));
    }

    /**
     * 逻辑组合转 bool。
     *
     * @param node 逻辑节点
     * @return DSL
     */
    private Map<String, Object> logic(BTreeNode node) {
        boolean or = "OR".equalsIgnoreCase(node.getOperator());
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put(or ? "should" : "must",
                List.of(treeToDsl(node.getLeft()), treeToDsl(node.getRight())));
        if (or) {
            inner.put("minimum_should_match", 1);
        }
        return Map.of("bool", inner);
    }

    /**
     * 组装 bool 查询。
     *
     * @param occur  子句名
     * @param clause 子查询
     * @return DSL
     */
    private Map<String, Object> bool(String occur, Map<String, Object> clause) {
        return Map.of("bool", Map.of(occur, List.of(clause)));
    }

    /**
     * 比较转 DSL。
     *
     * @param node 比较节点
     * @return DSL
     */
    private Map<String, Object> compare(BTreeNode node) {
        BTreeNode leftNode = node.getLeft();
        if (leftNode == null || leftNode.getType() != BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("ES 不支持函数条件（无 script 语义），只支持字段名比较");
        }
        String field = field(leftNode.getOperator());
        String op = node.getOperator() == null ? "=" : node.getOperator().trim().toUpperCase(Locale.ROOT);
        BTreeNode right = node.getRight();
        return switch (op) {
            case "=" -> Map.of("term", pair(field, scalar(right)));
            case "!=", "<>" -> bool("must_not", Map.of("term", pair(field, scalar(right))));
            case ">" -> range(field, "gt", scalar(right));
            case ">=" -> range(field, "gte", scalar(right));
            case "<" -> range(field, "lt", scalar(right));
            case "<=" -> range(field, "lte", scalar(right));
            case "LIKE" -> Map.of("wildcard", pair(field, wildcard(right)));
            case "NOT LIKE" -> bool("must_not", Map.of("wildcard", pair(field, wildcard(right))));
            case "IN" -> Map.of("terms", pair(field, values(right)));
            case "NOT IN" -> bool("must_not", Map.of("terms", pair(field, values(right))));
            case "BETWEEN" -> between(field, right);
            case "NOT BETWEEN" -> bool("must_not", between(field, right));
            case "IS NULL" -> bool("must_not", Map.of("exists", Map.of("field", field)));
            case "IS NOT NULL" -> Map.of("exists", Map.of("field", field));
            default -> throw new UnsupportedOperationException("ES 不支持操作符: " + op);
        };
    }

    /**
     * 组装 range。
     *
     * @param field 字段
     * @param op    比较符
     * @param value 值
     * @return DSL
     */
    private Map<String, Object> range(String field, String op, Object value) {
        return Map.of("range", pair(field, pair(op, value)));
    }

    /**
     * 允许 null 值的单键映射。
     *
     * @param key   键
     * @param value 值（允许 null）
     * @return 有序映射
     */
    private static Map<String, Object> pair(String key, Object value) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(key, value);
        return map;
    }

    /**
     * 组装 BETWEEN range。
     *
     * @param field 字段
     * @param node  区间节点
     * @return DSL
     */
    private Map<String, Object> between(String field, BTreeNode node) {
        if (node == null || node.getLeft() == null || node.getRight() == null) {
            throw new IllegalArgumentException("BETWEEN 需要上下界");
        }
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("gte", node.getLeft().getValue());
        bounds.put("lte", node.getRight().getValue());
        return Map.of("range", Map.of(field, bounds));
    }

    /**
     * 取节点标量值。
     *
     * @param node 节点
     * @return 值
     */
    private Object scalar(BTreeNode node) {
        if (node == null) {
            throw new IllegalArgumentException("比较右侧缺少取值");
        }
        if (node.getType() == BTreeNode.Type.COLUMN) {
            throw new UnsupportedOperationException("ES 不支持列对列比较");
        }
        return node.getValue();
    }

    /**
     * LIKE 转 wildcard。
     *
     * @param node 取值节点
     * @return wildcard 映射
     */
    private Map<String, Object> wildcard(BTreeNode node) {
        Object value = scalar(node);
        String pattern = value == null ? "" : String.valueOf(value).replace("%", "*").replace("_", "?");
        return Map.of("value", pattern);
    }

    /**
     * IN 取值。
     *
     * @param node 取值节点
     * @return 值集合
     */
    private List<Object> values(BTreeNode node) {
        Object value = scalar(node);
        if (value instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (value instanceof Object[] array) {
            return new ArrayList<>(java.util.Arrays.asList(array));
        }
        if (value instanceof String text) {
            return com.chua.common.support.lang.datasource.transfer.SqlStatements.parseInlineList(text);
        }
        throw new IllegalArgumentException("IN 取值必须是集合: " + value);
    }

    /**
     * 校验字段名。
     *
     * @param name 字段
     * @return 字段
     */
    private String field(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("字段名不能为空");
        }
        return name.trim();
    }

    // ==================== 反向 ====================

    /**
     * 反向解析 bulk NDJSON。
     *
     * @param text NDJSON
     * @return 可移植语句
     */
    @SuppressWarnings("unchecked")
    private SqlTransferStatement reverseBulk(String text) {
        String[] lines = text.split("\n");
        String table = "_";
        List<String> columns = new ArrayList<>();
        List<List<Object>> rows = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith(BULK_INDEX)) {
                Map<String, Object> action = JsonText.parseObject(line);
                Object index = ((Map<String, Object>) action.get("index")).get("_index");
                table = index == null ? "_" : String.valueOf(index);
                continue;
            }
            Map<String, Object> doc = JsonText.parseObject(line);
            if (columns.isEmpty()) {
                columns.addAll(doc.keySet());
            }
            List<Object> row = new ArrayList<>();
            for (String column : columns) {
                row.add(doc.get(column));
            }
            rows.add(row);
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("bulk NDJSON 中没有文档: " + abbreviate(text));
        }
        return SqlTransferStatement.insert(table, columns, rows);
    }

    /**
     * 反向解析搜索请求体。
     *
     * @param body 请求体
     * @return 可移植语句
     */
    @SuppressWarnings("unchecked")
    private SqlTransferStatement reverseSelect(Map<String, Object> body) {
        BTreeNode where = body.containsKey("query") ? dslToTree(body.get("query")) : null;
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        Object sort = body.get("sort");
        if (sort instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    continue;
                }
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    Object order = ((Map<String, Object>) entry.getValue()).get("order");
                    sorts.add(new SqlTransferStatement.Sort(String.valueOf(entry.getKey()),
                            "desc".equalsIgnoreCase(String.valueOf(order))));
                }
            }
        }
        int offset = body.get("from") instanceof Number number ? number.intValue() : 0;
        int limit = body.get("size") instanceof Number number ? number.intValue() : 0;
        List<String> columns = new ArrayList<>();
        Object source = body.get("_source");
        if (source instanceof List<?> list) {
            for (Object item : list) {
                columns.add(String.valueOf(item));
            }
        }
        return SqlTransferStatement.select("_", columns, columns.isEmpty(), where, sorts, limit, offset);
    }

    /**
     * 反向解析 _update_by_query 请求体。
     *
     * @param body 请求体
     * @return 可移植语句
     */
    @SuppressWarnings("unchecked")
    private SqlTransferStatement reverseUpdate(Map<String, Object> body) {
        Map<String, Object> script = (Map<String, Object>) body.get("script");
        Object paramsValue = script.get("params");
        Map<String, Object> values = new LinkedHashMap<>();
        if (paramsValue instanceof Map<?, ?> params) {
            for (Map.Entry<?, ?> entry : params.entrySet()) {
                values.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        } else {
            throw new IllegalArgumentException("ES 更新请求缺少 params");
        }
        BTreeNode where = body.containsKey("query") ? dslToTree(body.get("query")) : null;
        return SqlTransferStatement.update("_", values, where);
    }

    /**
     * 反向解析聚合请求体（terms 链 + 指标 aggs）。
     *
     * @param body 请求体
     * @return 可移植语句
     */
    @SuppressWarnings("unchecked")
    private SqlTransferStatement reverseAggregate(Map<String, Object> body) {
        Object aggsValue = body.get("aggs");
        if (!(aggsValue instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("ES 聚合请求缺少 aggs");
        }
        List<String> groupColumns = new ArrayList<>();
        List<SqlTransferStatement.Projection> aggregateProjections = new ArrayList<>();
        List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
        int limit = 0;
        Map<String, Object> level = (Map<String, Object>) aggsValue;
        while (true) {
            boolean foundBucket = false;
            for (Map.Entry<String, Object> entry : level.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> bucket) || !bucket.containsKey("terms")) {
                    continue;
                }
                foundBucket = true;
                Map<String, Object> terms = (Map<String, Object>) bucket.get("terms");
                String column = String.valueOf(terms.get("field"));
                groupColumns.add(column);
                if (limit == 0) {
                    // terms size=1000 是本转换器「无 LIMIT」的哨兵值，反向不再回填 LIMIT 1000
                    Object size = terms.get("size");
                    if (size instanceof Number number && number.intValue() != 1000) {
                        limit = number.intValue();
                    }
                }
                Object order = terms.get("order");
                if (order instanceof Map<?, ?> om) {
                    for (Map.Entry<?, ?> oe : om.entrySet()) {
                        String key = String.valueOf(oe.getKey());
                        boolean desc = "desc".equalsIgnoreCase(String.valueOf(oe.getValue()));
                        sorts.add(new SqlTransferStatement.Sort("_key".equals(key) ? column : key, desc));
                    }
                }
                Object sub = bucket.get("aggs");
                level = sub instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
                break;
            }
            if (!foundBucket) {
                for (Map.Entry<String, Object> entry : level.entrySet()) {
                    aggregateProjections.add(metricProjection(entry.getKey(), entry.getValue()));
                }
                break;
            }
        }
        List<SqlTransferStatement.Projection> projections = new ArrayList<>();
        for (String column : groupColumns) {
            projections.add(new SqlTransferStatement.Projection(BTreeNode.column(column), null));
        }
        projections.addAll(aggregateProjections);
        List<BTreeNode> groupNodes = new ArrayList<>();
        for (String column : groupColumns) {
            groupNodes.add(BTreeNode.column(column));
        }
        BTreeNode where = body.containsKey("query") ? dslToTree(body.get("query")) : null;
        return SqlTransferStatement.select("_", projections, where, sorts, groupNodes, null, limit, 0);
    }

    /**
     * 反向构造聚合投影。
     *
     * @param alias 聚合别名（aggs 键）
     * @param value 指标映射
     * @return 投影
     */
    @SuppressWarnings("unchecked")
    private static SqlTransferStatement.Projection metricProjection(String alias, Object value) {
        if (!(value instanceof Map<?, ?> metricMap)) {
            throw new IllegalArgumentException("ES 聚合指标不是对象: " + value);
        }
        Map.Entry<?, ?> metric = metricMap.entrySet().iterator().next();
        String name = String.valueOf(metric.getKey());
        String field = String.valueOf(((Map<String, Object>) metric.getValue()).get("field"));
        return switch (name) {
            case "value_count" -> new SqlTransferStatement.Projection(
                    BTreeNode.function("COUNT", BTreeNode.raw("*")), alias);
            case "sum", "avg", "min", "max" -> new SqlTransferStatement.Projection(
                    BTreeNode.function(name.toLowerCase(Locale.ROOT), BTreeNode.column(field)), alias);
            default -> throw new UnsupportedOperationException("无法反向解析 ES 聚合指标: " + name);
        };
    }

    /**
     * Query DSL 转表达式树。
     *
     * @param dsl DSL
     * @return 表达式树；{@code match_all} 返回 null
     */
    @SuppressWarnings("unchecked")
    private BTreeNode dslToTree(Object dsl) {
        if (!(dsl instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("ES 查询节点不是对象: " + dsl);
        }
        if (map.containsKey("bool")) {
            return boolToTree((Map<String, Object>) map.get("bool"));
        }
        if (map.containsKey("match_all")) {
            return null;
        }
        if (map.containsKey("term")) {
            return termToTree((Map<String, Object>) map.get("term"));
        }
        if (map.containsKey("terms")) {
            return termsToTree((Map<String, Object>) map.get("terms"));
        }
        if (map.containsKey("range")) {
            return rangeToTree((Map<String, Object>) map.get("range"));
        }
        if (map.containsKey("wildcard")) {
            return wildcardToTree((Map<String, Object>) map.get("wildcard"));
        }
        if (map.containsKey("exists")) {
            Object field = ((Map<String, Object>) map.get("exists")).get("field");
            return BTreeNode.compare("IS NOT NULL", BTreeNode.column(String.valueOf(field)), null);
        }
        throw new UnsupportedOperationException("无法反向解析 ES 查询节点: " + map.keySet());
    }

    /**
     * bool 转表达式树。
     *
     * @param bool bool 映射
     * @return 表达式树
     */
    @SuppressWarnings("unchecked")
    private BTreeNode boolToTree(Map<String, Object> bool) {
        BTreeNode result = null;
        if (bool.get("must") instanceof List<?> list) {
            for (Object item : list) {
                result = and(result, dslToTree(item));
            }
        }
        if (bool.get("should") instanceof List<?> list) {
            for (Object item : list) {
                BTreeNode node = dslToTree(item);
                result = result == null ? node : BTreeNode.or(result, node);
            }
        }
        if (bool.get("must_not") instanceof List<?> list) {
            for (Object item : list) {
                BTreeNode node = dslToTree(item);
                result = and(result, node == null ? null : BTreeNode.not(node));
            }
        }
        return result;
    }

    /**
     * term 转表达式树。
     *
     * @param term term 映射
     * @return 表达式树
     */
    private BTreeNode termToTree(Map<String, Object> term) {
        Map.Entry<String, Object> entry = term.entrySet().iterator().next();
        return BTreeNode.compare("=", BTreeNode.column(entry.getKey()), BTreeNode.value(entry.getValue()));
    }

    /**
     * terms 转表达式树。
     *
     * @param terms terms 映射
     * @return 表达式树
     */
    private BTreeNode termsToTree(Map<String, Object> terms) {
        Map.Entry<String, Object> entry = terms.entrySet().iterator().next();
        return BTreeNode.compare("IN", BTreeNode.column(entry.getKey()), BTreeNode.value(entry.getValue()));
    }

    /**
     * range 转表达式树。
     *
     * @param range range 映射
     * @return 表达式树
     */
    @SuppressWarnings("unchecked")
    private BTreeNode rangeToTree(Map<String, Object> range) {
        Map.Entry<String, Object> entry = range.entrySet().iterator().next();
        String field = entry.getKey();
        Map<String, Object> bounds = (Map<String, Object>) entry.getValue();
        BTreeNode column = BTreeNode.column(field);
        if (bounds.containsKey("gte") && bounds.containsKey("lte")) {
            return BTreeNode.compare("BETWEEN", column, BTreeNode.compare("AND",
                    BTreeNode.value(bounds.get("gte")), BTreeNode.value(bounds.get("lte"))));
        }
        for (Map.Entry<String, Object> bound : bounds.entrySet()) {
            String op = switch (bound.getKey()) {
                case "gt" -> ">";
                case "gte" -> ">=";
                case "lt" -> "<";
                case "lte" -> "<=";
                default -> throw new UnsupportedOperationException("ES 不支持的区间比较: " + bound.getKey());
            };
            return BTreeNode.compare(op, column, BTreeNode.value(bound.getValue()));
        }
        throw new IllegalArgumentException("ES range 缺少边界");
    }

    /**
     * wildcard 转表达式树。
     *
     * @param wildcard wildcard 映射
     * @return 表达式树
     */
    private BTreeNode wildcardToTree(Map<String, Object> wildcard) {
        Map.Entry<String, Object> entry = wildcard.entrySet().iterator().next();
        Object value = entry.getValue();
        Object pattern = value instanceof Map<?, ?> map ? map.get("value") : value;
        String like = String.valueOf(pattern).replace("*", "%").replace("?", "_");
        return BTreeNode.compare("LIKE", BTreeNode.column(entry.getKey()), BTreeNode.value(like));
    }

    /**
     * 合并 AND。
     *
     * @param left  左
     * @param right 右
     * @return 表达式树
     */
    private BTreeNode and(BTreeNode left, BTreeNode right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return BTreeNode.and(left, right);
    }

    /**
     * 截断长文本用于报错。
     *
     * @param text 文本
     * @return 截断文本
     */
    private static String abbreviate(String text) {
        String normalized = text.replace('\n', ' ').trim();
        return normalized.length() <= 120 ? normalized : normalized.substring(0, 117) + "...";
    }
}
