package com.chua.datasource.support.jsonsql;

import com.chua.common.support.lang.datasource.engine.SqlInvocation;
import com.chua.common.support.lang.datasource.transfer.JsonText;
import com.chua.common.support.lang.datasource.transfer.SqlTransferStatement;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.spi.ServiceProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JSON→SQL 编译门户。
 *
 * <p>业务 JSON 只有一个根表对象（{@code Table} 或 {@code Table[]}），普通字段表达条件，
 * {@code @} 表达控制项。操作类型由调用方入口 {@link JsonSqlOperation} 决定，业务 JSON
 * 不携带 action/where/parameters/allowAll 等内部字段。物理表名、列名来自
 * {@link JsonSqlMapping}（默认实现复用 EntityFieldMapper 的 MyBatis 注解解析），
 * 所有值一律参数化绑定，标识符一律经 {@link SqlName} 校验。</p>
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * JsonSqlPlan plan = JsonSqlCompiler.compile(
 *         "{\"User[]\":{\"id\":[1,2],\"name\":\"%Tom%\",\"@\":{\"order\":\"-id\",\"count\":20}}}",
 *         JsonSqlMapping.of(User.class), JsonSqlOperation.SELECT);
 * SqlInvocation invocation = plan.invocation();
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.56
 */
public final class JsonSqlCompiler {

    /** 区间语法：{@code [1 TO 10]} / {@code (1 TO 10]} / {@code [1 TO 10)} / {@code (1 TO 10)}。 */
    private static final Pattern RANGE = Pattern.compile("^([(\\[])\\s*(.*?)\\s+TO\\s+(.*?)\\s*([)\\]])$");
    /** LIKE 值标志。 */
    private static final char LIKE = '%';
    /** 允许的函数白名单。 */
    private static final Set<String> FUNCTIONS = Set.of(
            "COUNT", "SUM", "AVG", "MIN", "MAX", "LOWER", "UPPER", "LENGTH");
    /** 业务 JSON 禁止出现在 @ 中的内部字段。 */
    private static final Set<String> FORBIDDEN_CONTROL = Set.of(
            "action", "where", "parameters", "allowall", "table", "mapping", "rawsql", "sql", "allowallwrite");
    /** 分页上限。 */
    private static final int MAX_COUNT = 10000;

    private JsonSqlCompiler() {
    }

    /**
     * 编译 JSON 文本。
     *
     * @param json      标准 JSON 文本
     * @param mapping   逻辑名映射；null 时取 SPI 默认实现
     * @param operation 操作类型
     * @return 编译结果
     */
    public static JsonSqlPlan compile(String json, JsonSqlMapping mapping, JsonSqlOperation operation) {
        Object parsed = JsonText.parse(json);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new JsonSqlException("JSON 根必须是对象");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) map;
        return compile(root, mapping, operation);
    }

    /**
     * 编译已解析的 JSON 对象。
     *
     * @param request   请求对象（根为「逻辑表名 → 表对象」）
     * @param mapping   逻辑名映射；null 时取 SPI 默认实现
     * @param operation 操作类型
     * @return 编译结果
     */
    public static JsonSqlPlan compile(Map<String, Object> request, JsonSqlMapping mapping, JsonSqlOperation operation) {
        if (request == null || request.size() != 1) {
            throw new JsonSqlException("JSON 根必须且只能包含一个逻辑表对象");
        }
        if (operation == null) {
            throw new JsonSqlException("操作类型不能为空");
        }
        JsonSqlMapping useMapping = mapping == null
                ? ServiceProvider.of(JsonSqlMapping.class).getExtension("entity") : mapping;
        if (useMapping == null) {
            throw new JsonSqlException("未找到 JsonSqlMapping 实现，请传入映射或注册 SPI 实现");
        }
        Map.Entry<String, Object> entry = request.entrySet().iterator().next();
        String key = entry.getKey();
        boolean arrayRoot = key.endsWith("[]");
        String logical = arrayRoot ? key.substring(0, key.length() - 2) : key;
        if (!(entry.getValue() instanceof Map<?, ?> body)) {
            throw new JsonSqlException("表对象必须是 JSON 对象: " + key);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> tableObject = (Map<String, Object>) body;
        JsonSqlMapping.Entry table = useMapping.table(logical);
        if (table == null) {
            throw new JsonSqlException("未登记的逻辑表: " + logical);
        }
        checkOperation(useMapping, logical, operation);
        if (operation == JsonSqlOperation.SELECT && !arrayRoot) {
            throw new JsonSqlException("查询列表必须使用 Table[] 形态: " + logical);
        }
        if (operation == JsonSqlOperation.INSERT && arrayRoot) {
            throw new JsonSqlException("INSERT 不使用 Table[] 形态: " + logical);
        }

        Renderer renderer = new Renderer(useMapping);
        Scope scope = new Scope(logical, table.physical(), renderer.nextAlias(), null);
        String sql = switch (operation) {
            case SELECT -> renderer.renderSelect(scope, tableObject, false);
            case COUNT -> renderer.renderSelect(scope, tableObject, true);
            case INSERT -> renderer.renderInsert(scope, tableObject);
            case UPDATE -> renderer.renderUpdate(scope, tableObject);
            case DELETE -> renderer.renderDelete(scope, tableObject);
        };
        SqlInvocation.Type invocationType = switch (operation) {
            case SELECT, COUNT -> SqlInvocation.Type.QUERY;
            default -> SqlInvocation.Type.EXECUTE;
        };
        SqlInvocation invocation = new SqlInvocation(invocationType, sql, renderer.parameters);
        SqlTransferStatement statement = renderer.statement == null ? null : renderer.statement;
        return new JsonSqlPlan(statement, invocation);
    }



    /**
     * 校验操作是否被映射允许。
     *
     * @param mapping   映射
     * @param logical   逻辑表
     * @param operation 操作
     */
    private static void checkOperation(JsonSqlMapping mapping, String logical, JsonSqlOperation operation) {
        Set<String> allowed = mapping.allowedOperations(logical);
        if (allowed != null && !allowed.contains(operation.name())) {
            throw new JsonSqlException("表 " + logical + " 不允许操作 " + operation);
        }
    }

    /**
     * SQL 渲染器（一次编译一个实例，持有参数列表与别名序列）。
     */
    private static final class Renderer {

        private final JsonSqlMapping mapping;
        private final List<Object> parameters = new ArrayList<>();
        private final Set<String> projectionAliases = new java.util.LinkedHashSet<>();
        private SqlTransferStatement statement;
        private int aliasSeq;

        private Renderer(JsonSqlMapping mapping) {
            this.mapping = mapping;
        }

        private String nextAlias() {
            return "t" + aliasSeq++;
        }

        /**
         * 渲染 SELECT / COUNT。
         *
         * @param scope    根作用域
         * @param object   表对象
         * @param countOnly 是否 COUNT(*)
         * @return SQL
         */
        private String renderSelect(Scope scope, Map<String, Object> object, boolean countOnly) {
            return renderSelect(scope, object, countOnly, false);
        }

        /**
         * 渲染 SELECT / COUNT。
         *
         * @param scope     根作用域
         * @param object    表对象
         * @param countOnly 是否 COUNT(*)
         * @param subquery  是否子查询（不构建 statement）
         * @return SQL
         */
        private String renderSelect(Scope scope, Map<String, Object> object, boolean countOnly, boolean subquery) {
            Map<String, Object> control = controlOf(object);
            List<String> joins = renderJoins(scope, control);
            String where = renderConditions(scope, withoutControl(object), "WHERE");
            String group = renderGroup(scope, control);
            String having = renderHaving(scope, control);
            String order = renderOrder(scope, control);
            String paging = renderPaging(control);
            String exists = renderExists(scope, control);
            StringBuilder sb = new StringBuilder("SELECT ");
            if (countOnly) {
                sb.append("COUNT(*)");
            } else {
                sb.append(renderColumns(scope, control));
            }
            sb.append(" FROM ").append(scope.physical).append(' ').append(scope.alias);
            for (String join : joins) {
                sb.append(' ').append(join);
            }
            String combinedWhere = combine(where, exists);
            if (!combinedWhere.isEmpty()) {
                sb.append(" WHERE ").append(combinedWhere);
            }
            if (!group.isEmpty()) {
                sb.append(" GROUP BY ").append(group);
            }
            if (!having.isEmpty()) {
                sb.append(" HAVING ").append(having);
            }
            if (!order.isEmpty()) {
                sb.append(" ORDER BY ").append(order);
            }
            sb.append(paging);
            // 分页参数必须最后追加，确保 ? 与参数顺序严格一致
            appendPagingParams(control, sb);
            if (subquery) {
                return sb.toString();
            }
            if (joins.isEmpty() && !countOnly && statement == null) {
                statement = buildStatement(scope, control, combinedWhere, having, order, paging);
            }
            return sb.toString();
        }

        /**
         * 构建单表语义模型（供转换与审计；含 JOIN / 子查询时不适配本模型）。
         */
        private SqlTransferStatement buildStatement(Scope scope, Map<String, Object> control,
                                                    String where, String having, String order, String paging) {
            // 语义模型承载不含别名的物理表 SQL（SqlTransferStatement 无表别名位），
            // 有别名/表达式/参数化条件时仅由 invocation 承载完整 SQL。
            if (where.contains("?") || having.contains("?")) {
                return null;
            }
            String table = scope.physical;
            List<SqlTransferStatement.Projection> projections = new ArrayList<>();
            Object columns = control.get("column");
            if (columns instanceof List<?> list && !list.isEmpty()) {
                for (Object item : list) {
                    if (item instanceof String name) {
                        String physical = stripAlias(columnOf(scope, name), scope.alias);
                        projections.add(new SqlTransferStatement.Projection(
                                com.chua.common.support.lang.ast.BTreeNode.column(physical), null));
                    } else {
                        return null;
                    }
                }
            }
            List<SqlTransferStatement.Sort> sorts = new ArrayList<>();
            if (order != null && !order.isEmpty()) {
                for (String part : order.split(",")) {
                    String trimmed = part.trim();
                    boolean desc = trimmed.startsWith("-");
                    if (desc || trimmed.startsWith("+")) {
                        trimmed = trimmed.substring(1);
                    }
                    sorts.add(new SqlTransferStatement.Sort(stripAlias(columnOf(scope, trimmed), scope.alias), desc));
                }
            }
            com.chua.common.support.lang.ast.BTreeNode whereNode = where.isEmpty() ? null
                    : com.chua.common.support.lang.ast.BTreeNode.raw(stripAlias(where, scope.alias));
            com.chua.common.support.lang.ast.BTreeNode havingNode = having.isEmpty() ? null
                    : com.chua.common.support.lang.ast.BTreeNode.raw(having);
            int limit = 0;
            int offset = 0;
            Matcher matcher = Pattern.compile(" LIMIT (\\d+)(?: OFFSET (\\d+))?").matcher(paging);
            if (matcher.find()) {
                limit = Integer.parseInt(matcher.group(1));
                offset = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
            }
            return new SqlTransferStatement(SqlTransferStatement.Type.SELECT, table, projections,
                    whereNode, sorts, List.of(), havingNode, limit, offset, Map.of(), List.of());
        }

        /**
         * 去掉单表 SQL 中的表别名前缀。
         *
         * @param text  含别名的 SQL
         * @param alias 根表别名
         * @return 无别名 SQL
         */
        private static String stripAlias(String text, String alias) {
            return text.replace(alias + ".", "");
        }

        /**
         * 渲染 INSERT。
         *
         * @param scope  根作用域
         * @param object 表对象
         * @return SQL
         */
        private String renderInsert(Scope scope, Map<String, Object> object) {
            Map<String, Object> control = controlOf(object);
            List<Map<String, Object>> rows;
            if (control.containsKey("rows")) {
                Object rowsValue = control.get("rows");
                if (!(rowsValue instanceof List<?> list) || list.isEmpty()) {
                    throw new JsonSqlException("rows 必须是非空数组");
                }
                rows = new ArrayList<>();
                for (Object item : list) {
                    if (!(item instanceof Map<?, ?> map)) {
                        throw new JsonSqlException("rows 每一项必须是对象");
                    }
                    rows.add(checkKeys(map));
                }
                if (withoutControl(object).size() != 1) {
                    throw new JsonSqlException("rows 与普通字段不能同时作为 INSERT 值");
                }
            } else {
                Map<String, Object> fields = withoutControl(object);
                if (fields.isEmpty()) {
                    throw new JsonSqlException("INSERT 至少需要一列值");
                }
                rows = List.of(fields);
            }
            List<String> logicalColumns = new ArrayList<>(rows.getFirst().keySet());
            List<String> physicalColumns = new ArrayList<>(logicalColumns.size());
            for (String column : logicalColumns) {
                physicalColumns.add(physicalColumn(scope, column, true));
            }
            StringBuilder sb = new StringBuilder("INSERT INTO ").append(scope.physical).append(" (")
                    .append(String.join(", ", physicalColumns)).append(") VALUES ");
            for (int i = 0; i < rows.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                Map<String, Object> row = rows.get(i);
                sb.append('(');
                for (int j = 0; j < logicalColumns.size(); j++) {
                    if (j > 0) {
                        sb.append(", ");
                    }
                    Object value = row.get(logicalColumns.get(j));
                    if (value instanceof Map<?, ?>) {
                        throw new JsonSqlException("INSERT 值只能是标量或 null");
                    }
                    appendParameter(sb, value);
                }
                sb.append(')');
            }
            return sb.toString();
        }

        /**
         * 渲染 UPDATE：MyBatis 注解主键字段作为 WHERE 条件，其余字段作为 SET 值。
         *
         * <p>业务 JSON 不提交 action / where，条件与写入值由注解元数据区分；
         * 没有任何主键字段时拒绝全表更新。</p>
         *
         * @param scope  根作用域
         * @param object 表对象
         * @return SQL
         */
        private String renderUpdate(Scope scope, Map<String, Object> object) {
            controlOf(object);
            Map<String, Object> fields = withoutControl(object);
            Map<String, Object> conditions = new LinkedHashMap<>();
            Map<String, Object> assignments = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : fields.entrySet()) {
                JsonSqlMapping.Entry mapped = mapping.field(scope.logical, entry.getKey());
                if (mapped == null) {
                    throw new JsonSqlException("未登记的逻辑字段: " + scope.logical + "." + entry.getKey());
                }
                if (mapped.primaryKey()) {
                    conditions.put(entry.getKey(), entry.getValue());
                } else {
                    assignments.put(entry.getKey(), entry.getValue());
                }
            }
            if (assignments.isEmpty()) {
                throw new JsonSqlException("UPDATE 至少需要一个非主键 SET 字段");
            }
            if (conditions.isEmpty()) {
                throw new JsonSqlException("UPDATE 缺少主键条件，禁止无条件全表更新");
            }
            StringBuilder sb = new StringBuilder("UPDATE ").append(scope.physical).append(' ').append(scope.alias)
                    .append(" SET ");
            boolean first = true;
            for (Map.Entry<String, Object> entry : assignments.entrySet()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(physicalColumn(scope, entry.getKey(), true)).append(" = ");
                if (entry.getValue() instanceof Map<?, ?>) {
                    sb.append(renderExpression(scope, entry.getValue()));
                } else {
                    appendParameter(sb, entry.getValue());
                }
            }
            String condition = renderConditions(scope, conditions, "WHERE");
            sb.append(" WHERE ").append(condition);
            return sb.toString();
        }

        /**
         * 渲染 DELETE。
         *
         * @param scope  根作用域
         * @param object 表对象
         * @return SQL
         */
        private String renderDelete(Scope scope, Map<String, Object> object) {
            Map<String, Object> control = controlOf(object);
            String condition = renderConditions(scope, withoutControl(object), "WHERE");
            if (condition.isEmpty()) {
                throw new JsonSqlException("DELETE 禁止无条件全表删除");
            }
            return "DELETE FROM " + scope.physical + ' ' + scope.alias + " WHERE " + condition;
        }

        /**
         * 渲染投影列。
         *
         * @param scope   作用域
         * @param control @ 控制对象
         * @return 投影文本
         */
        private String renderColumns(Scope scope, Map<String, Object> control) {
            Object column = control.get("column");
            if (column == null) {
                return "*";
            }
            if (!(column instanceof List<?> list) || list.isEmpty()) {
                throw new JsonSqlException("@.column 必须是数组");
            }
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof String name) {
                    parts.add(columnOf(scope, name));
                } else if (item instanceof Map<?, ?> map) {
                    String projection = renderProjectionItem(scope, map);
                    parts.add(projection);
                    if (projection.contains(" AS ")) {
                        projectionAliases.add(projection.substring(projection.lastIndexOf(" AS ") + 4));
                    }
                } else {
                    throw new JsonSqlException("@.column 元素只能是字符串或对象");
                }
            }
            return String.join(", ", parts);
        }

        /**
         * 渲染单个投影项。
         *
         * @param scope 作用域
         * @param map   投影对象
         * @return 投影文本
         */
        private String renderProjectionItem(Scope scope, Map<?, ?> map) {
            String alias = map.get("alias") == null ? null : SqlName.checkSimple(String.valueOf(map.get("alias")), "别名");
            String expr;
            if (map.containsKey("$fn")) {
                expr = renderFunction(scope, map);
            } else if (map.containsKey("field")) {
                expr = columnOf(scope, String.valueOf(map.get("field")));
            } else {
                throw new JsonSqlException("投影对象必须包含 field 或 $fn");
            }
            return alias == null ? expr : expr + " AS " + alias;
        }

        /**
         * 渲染 JOIN 列表。
         *
         * @param scope   根作用域
         * @param control @ 控制对象
         * @return JOIN 子句列表
         */
        private List<String> renderJoins(Scope scope, Map<String, Object> control) {
            Object joins = control.get("join");
            if (joins == null) {
                return List.of();
            }
            if (!(joins instanceof List<?> list)) {
                throw new JsonSqlException("@.join 必须是数组");
            }
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> joinMap) || joinMap.size() != 1) {
                    throw new JsonSqlException("@.join 每一项必须且只能包含一个「Table符号」对象");
                }
                Map.Entry<?, ?> joinEntry = joinMap.entrySet().iterator().next();
                String key = String.valueOf(joinEntry.getKey());
                String symbol = joinSymbol(key);
                String logical = key.substring(0, key.length() - symbol.length());
                JsonSqlMapping.Entry table = mapping.table(logical);
                if (table == null) {
                    throw new JsonSqlException("未登记的逻辑表: " + logical);
                }
                if (!(joinEntry.getValue() instanceof Map<?, ?> body)) {
                    throw new JsonSqlException("JOIN 对象必须是 JSON 对象: " + key);
                }
                Map<String, Object> joinObject = checkKeys(body);
                Map<String, Object> joinControl = controlOf(joinObject);
                if (!joinControl.isEmpty()) {
                    throw new JsonSqlException("JOIN 对象不允许 @ 控制项: " + key);
                }
                Scope joined = new Scope(logical, table.physical(), nextAlias(), symbol);
                String condition = renderConditions(scope, joinObject, "ON", joined);
                if (condition.isEmpty()) {
                    throw new JsonSqlException("JOIN 必须提供关联条件: " + key);
                }
                result.add(joinSql(symbol) + " " + joined.physical + ' ' + joined.alias + " ON " + condition);
                scope.joined.add(joined);
            }
            return result;
        }

        /**
         * 取表名末尾的关联符号。
         *
         * @param key 表名+符号
         * @return 符号
         */
        private static String joinSymbol(String key) {
            if (key.endsWith("><")) {
                return "><";
            }
            if (key.endsWith("<>")) {
                return "<>";
            }
            if (key.endsWith(">") || key.endsWith("<")) {
                return key.substring(key.length() - 1);
            }
            throw new JsonSqlException("JOIN 表名必须带关联符号 >|<|<>|>< : " + key);
        }

        /**
         * 关联符号转 SQL JOIN 类型。
         *
         * @param symbol 符号
         * @return SQL 片段
         */
        private static String joinSql(String symbol) {
            return switch (symbol) {
                case ">" -> "LEFT JOIN";
                case "<" -> "RIGHT JOIN";
                case "<>" -> "INNER JOIN";
                case "><" -> "FULL OUTER JOIN";
                default -> throw new JsonSqlException("不支持的 JOIN 符号: " + symbol);
            };
        }

        /**
         * 渲染 GROUP BY。
         *
         * @param scope   作用域
         * @param control @ 控制对象
         * @return GROUP BY 内容（不含关键字）
         */
        private String renderGroup(Scope scope, Map<String, Object> control) {
            Object group = control.get("group");
            if (group == null) {
                return "";
            }
            if (!(group instanceof List<?> list) || list.isEmpty()) {
                throw new JsonSqlException("@.group 必须是非空数组");
            }
            List<String> parts = new ArrayList<>();
            for (Object item : list) {
                parts.add(columnOf(scope, String.valueOf(item)));
            }
            return String.join(", ", parts);
        }

        /**
         * 渲染 HAVING。
         *
         * @param scope   作用域
         * @param control @ 控制对象
         * @return HAVING 内容（不含关键字）
         */
        private String renderHaving(Scope scope, Map<String, Object> control) {
            Object having = control.get("having");
            if (having == null) {
                return "";
            }
            if (!(having instanceof Map<?, ?> map)) {
                throw new JsonSqlException("@.having 必须是对象");
            }
            return renderConditions(scope, checkKeys(map), "HAVING");
        }

        /**
         * 渲染 ORDER BY。
         *
         * @param scope   作用域
         * @param control @ 控制对象
         * @return ORDER BY 内容（不含关键字）
         */
        private String renderOrder(Scope scope, Map<String, Object> control) {
            Object order = control.get("order");
            if (order == null) {
                return "";
            }
            if (!(order instanceof String text) || text.isBlank()) {
                throw new JsonSqlException("@.order 必须是字符串");
            }
            List<String> parts = new ArrayList<>();
            for (String raw : text.split(",")) {
                String item = raw.trim();
                if (item.isEmpty()) {
                    continue;
                }
                boolean desc = item.startsWith("-");
                if (desc || item.startsWith("+")) {
                    item = item.substring(1);
                }
                String column = projectionAliases.contains(item) ? SqlName.checkSimple(item, "排序列") : columnOf(scope, item);
                parts.add(column + (desc ? " DESC" : " ASC"));
            }
            return String.join(", ", parts);
        }

        /**
         * 渲染分页。
         *
         * @param control @ 控制对象
         * @return 分页子句
         */
        private String renderPaging(Map<String, Object> control) {
            Object count = control.get("count");
            Object page = control.get("page");
            if (count == null && page == null) {
                return "";
            }
            int limit = count == null ? 0 : intValue(count, "count");
            int offset = page == null ? 0 : intValue(page, "page");
            if (limit < 0 || offset < 0) {
                throw new JsonSqlException("page/count 不能为负数");
            }
            if (limit > MAX_COUNT) {
                throw new JsonSqlException("count 超过上限 " + MAX_COUNT);
            }
            if (offset > 0 && limit == 0) {
                throw new JsonSqlException("page 不能脱离 count 使用");
            }
            if (limit == 0) {
                return "";
            }
            return offset > 0 ? " LIMIT ? OFFSET ?" : " LIMIT ?";
        }

        /**
         * 在 SQL 末尾追加分页参数（因为分页在 SQL 中出现最晚）。
         *
         * @param control @ 控制对象
         * @param sql     已渲染 SQL
         */
        private void appendPagingParams(Map<String, Object> control, StringBuilder sql) {
            Object count = control.get("count");
            Object page = control.get("page");
            if (count == null) {
                return;
            }
            int limit = intValue(count, "count");
            int offset = page == null ? 0 : intValue(page, "page");
            if (limit <= 0) {
                return;
            }
            parameters.add(limit);
            if (offset > 0) {
                parameters.add(offset);
            }
        }

        /**
         * 渲染 exists / notExists。
         *
         * @param scope   作用域
         * @param control @ 控制对象
         * @return 条件文本
         */
        private String renderExists(Scope scope, Map<String, Object> control) {
            List<String> parts = new ArrayList<>();
            for (String key : List.of("exists", "notExists")) {
                Object value = control.get(key);
                if (value == null) {
                    continue;
                }
                if (!(value instanceof List<?> list)) {
                    throw new JsonSqlException("@." + key + " 必须是数组");
                }
                for (Object item : list) {
                    if (!(item instanceof Map<?, ?> map) || map.size() != 1) {
                        throw new JsonSqlException("@." + key + " 元素必须是单表对象");
                    }
                    Map.Entry<?, ?> entry = map.entrySet().iterator().next();
                    String logical = String.valueOf(entry.getKey());
                    if (!(entry.getValue() instanceof Map<?, ?> body)) {
                        throw new JsonSqlException("EXISTS 表对象必须是 JSON 对象");
                    }
                    JsonSqlMapping.Entry table = mapping.table(logical);
                    if (table == null) {
                        throw new JsonSqlException("未登记的逻辑表: " + logical);
                    }
                    Scope inner = new Scope(logical, table.physical(), nextAlias(), null);
                    String condition = renderConditions(scope, checkKeys(body), "WHERE", inner);
                    String prefix = "notExists".equals(key) ? "NOT EXISTS" : "EXISTS";
                    parts.add(prefix + " (SELECT 1 FROM " + inner.physical + ' ' + inner.alias
                            + (condition.isEmpty() ? "" : " WHERE " + condition) + ")");
                }
            }
            return String.join(" AND ", parts);
        }

        /**
         * 渲染条件集合。
         *
         * @param scope   当前作用域
         * @param fields  普通字段集合
         * @param keyword WHERE / HAVING / ON
         * @return 条件文本（不含关键字）
         */
        private String renderConditions(Scope scope, Map<String, Object> fields, String keyword) {
            return renderConditions(scope, fields, keyword, scope);
        }

        /**
         * 渲染条件集合（可指定 ON 的目标作用域）。
         *
         * @param scope      主作用域
         * @param fields     普通字段集合
         * @param keyword    WHERE / HAVING / ON
         * @param conditionScope 条件所在作用域
         * @return 条件文本
         */
        private String renderConditions(Scope scope, Map<String, Object> fields,
                                        String keyword, Scope conditionScope) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, Object> entry : fields.entrySet()) {
                parts.add(renderCondition(scope, entry.getKey(), entry.getValue(), conditionScope));
            }
            return String.join(" AND ", parts);
        }

        /**
         * 渲染单个字段条件。
         *
         * @param scope  当前作用域
         * @param key    字段键（可带 ! 前缀与比较后缀）
         * @param value  条件值
         * @param target 条件所在作用域
         * @return 条件文本
         */
        private String renderCondition(Scope scope, String key, Object value, Scope target) {
            if (value instanceof String ref && ref.startsWith("$ref:")) {
                String column = target == scope ? columnOf(scope, key) : columnOf(target, key);
                return column + " = " + columnOf(scope, ref.substring(5));
            }
            boolean negated = key.startsWith("!");
            String name = negated ? key.substring(1) : key;
            String op = "=";
            boolean forceEqual = false;
            if (name.endsWith(">=")) {
                op = ">=";
                name = name.substring(0, name.length() - 2);
            } else if (name.endsWith("<=")) {
                op = "<=";
                name = name.substring(0, name.length() - 2);
            } else if (name.endsWith(">")) {
                op = ">";
                name = name.substring(0, name.length() - 1);
            } else if (name.endsWith("<")) {
                op = "<";
                name = name.substring(0, name.length() - 1);
            } else if (name.endsWith("=")) {
                forceEqual = true;
                name = name.substring(0, name.length() - 1);
            }
            String column = columnOf(scope, name, target);
            if (value == null) {
                return column + (negated ? " IS NOT NULL" : " IS NULL");
            }
            if (value instanceof Map<?, ?> map && map.containsKey("$query")) {
                String subquery = renderSubquery(scope, map, column);
                return column + (negated ? " NOT IN (" : " IN (") + subquery + ")";
            }
            if (value instanceof Map<?, ?> || value instanceof List<?> && isExpressionList(value)) {
                String expression = renderExpression(scope, value);
                return column + " " + (negated ? "<>" : op) + " " + expression;
            }
            if (value instanceof List<?> list) {
                if (list.isEmpty()) {
                    return negated ? "1 = 1" : "1 = 0";
                }
                StringBuilder sb = new StringBuilder(column).append(negated ? " NOT IN (" : " IN (");
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    if (list.get(i) instanceof Map<?, ?>) {
                        throw new JsonSqlException("IN 列表元素只能是标量或 null");
                    }
                    appendParameter(sb, list.get(i));
                }
                return sb.append(')').toString();
            }
            if (value instanceof String text && !forceEqual) {
                Matcher range = RANGE.matcher(text);
                if (range.matches()) {
                    String low = range.group(2);
                    String high = range.group(3);
                    boolean lowInclusive = "[".equals(range.group(1));
                    boolean highInclusive = "]".equals(range.group(4));
                    if (low.isEmpty() || high.isEmpty()) {
                        throw new JsonSqlException("区间上下界不能为空: " + text);
                    }
                    StringBuilder lowSql = new StringBuilder();
                    appendParameter(lowSql, low);
                    StringBuilder highSql = new StringBuilder();
                    appendParameter(highSql, high);
                    if (negated) {
                        return "(" + column + (lowInclusive ? " < " : " <= ") + lowSql + " OR " + column
                                + (highInclusive ? " > " : " >= ") + highSql + ")";
                    }
                    return "(" + column + (lowInclusive ? " >= " : " > ") + lowSql + " AND " + column
                            + (highInclusive ? " <= " : " < ") + highSql + ")";
                }
                if (text.indexOf(LIKE) >= 0) {
                    appendParameter(null, text);
                    return column + (negated ? " NOT LIKE ?" : " LIKE ?");
                }
            }
            if (value instanceof Map<?, ?>) {
                return column + " " + (negated ? "<>" : op) + " " + renderExpression(scope, value);
            }
            appendParameter(null, value);
            return column + " " + (negated && "=".equals(op) ? "<>" : op) + " ?";
        }

        /**
         * 渲染子查询（IN / NOT IN）。
         *
         * @param outer  外层作用域
         * @param map    $query 对象
         * @param column 外层列
         * @return 子查询 SQL
         */
        private String renderSubquery(Scope outer, Map<?, ?> map, String column) {
            Object query = map.get("$query");
            if (!(query instanceof Map<?, ?> queryMap) || queryMap.size() != 1) {
                throw new JsonSqlException("$query 必须是单表对象");
            }
            Map.Entry<?, ?> entry = queryMap.entrySet().iterator().next();
            String logical = String.valueOf(entry.getKey());
            JsonSqlMapping.Entry table = mapping.table(logical);
            if (table == null) {
                throw new JsonSqlException("未登记的逻辑表: " + logical);
            }
            if (!(entry.getValue() instanceof Map<?, ?> body)) {
                throw new JsonSqlException("子查询表对象必须是 JSON 对象");
            }
            Map<String, Object> object = checkKeys(body);
            Scope inner = new Scope(logical, table.physical(), nextAlias(), null);
            outer.children.add(inner);
            return renderSelect(inner, object, false, true);
        }

        /**
         * 渲染表达式对象（$fn / $ref / $query）。
         *
         * @param scope 作用域
         * @param value 表达式值
         * @return SQL 表达式
         */
        private String renderExpression(Scope scope, Object value) {
            if (value instanceof Map<?, ?> map) {
                if (map.containsKey("$fn")) {
                    return renderFunction(scope, map);
                }
                if (map.containsKey("$ref")) {
                    return columnOf(scope, String.valueOf(map.get("$ref")));
                }
                if (map.containsKey("$query")) {
                    return "(" + renderSubquery(scope, map, "") + ")";
                }
                throw new JsonSqlException("未知表达式对象，仅支持 $fn / $ref / $query: " + map.keySet());
            }
            if (value instanceof List<?> list) {
                List<String> parts = new ArrayList<>();
                for (Object item : list) {
                    parts.add(renderExpression(scope, item));
                }
                return "(" + String.join(", ", parts) + ")";
            }
            StringBuilder sb = new StringBuilder();
            appendParameter(sb, value);
            return sb.toString();
        }

        /**
         * 渲染白名单函数。
         *
         * @param scope 作用域
         * @param map   函数对象
         * @return 函数 SQL
         */
        private String renderFunction(Scope scope, Map<?, ?> map) {
            String name = String.valueOf(map.get("$fn")).toUpperCase(Locale.ROOT);
            if (!FUNCTIONS.contains(name)) {
                throw new JsonSqlException("不支持的函数: " + name);
            }
            Object arg = map.get("arg");
            Object args = map.get("args");
            List<String> parts = new ArrayList<>();
            if (arg != null) {
                parts.add("*".equals(arg) ? "*" : columnOf(scope, String.valueOf(arg)));
            }
            if (args instanceof List<?> list) {
                for (Object item : list) {
                    parts.add("*".equals(item) ? "*" : columnOf(scope, String.valueOf(item)));
                }
            }
            if (parts.isEmpty()) {
                if (!"COUNT".equals(name)) {
                    throw new JsonSqlException("函数 " + name + " 缺少参数");
                }
                parts.add("*");
            }
            return name + "(" + String.join(", ", parts) + ")";
        }

        /**
         * 判断列表是否为表达式列表（元素存在 $fn / $ref）。
         *
         * @param value 值
         * @return true 表示表达式列表
         */
        private static boolean isExpressionList(Object value) {
            if (!(value instanceof List<?> list)) {
                return false;
            }
            for (Object item : list) {
                if (item instanceof Map<?, ?> map && (map.containsKey("$fn") || map.containsKey("$ref") || map.containsKey("$query"))) {
                    return true;
                }
            }
            return false;
        }

        /**
         * 解析列引用（支持 Table.field / field，并校验映射与作用域）。
         *
         * @param scope  当前作用域
         * @param name   逻辑列名
         * @return 带别名的物理列
         */
        private String columnOf(Scope scope, String name) {
            return columnOf(scope, name, scope);
        }

        /**
         * 解析列引用（可指定别名作用域，用于 JOIN ON）。
         *
         * @param scope  当前作用域
         * @param name   逻辑列名
         * @param target 目标作用域
         * @return 带别名的物理列
         */
        private String columnOf(Scope scope, String name, Scope target) {
            if (name == null || name.isBlank()) {
                throw new JsonSqlException("列名不能为空");
            }
            String logicalTable = target.logical;
            String logicalField = name;
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                logicalTable = name.substring(0, dot);
                logicalField = name.substring(dot + 1);
                if (scope.resolve(logicalTable) == null) {
                    throw new JsonSqlException("未知的逻辑表引用: " + logicalTable);
                }
            }
            Scope resolved = scope.resolve(logicalTable);
            if (resolved == null) {
                throw new JsonSqlException("未知的逻辑表引用: " + logicalTable);
            }
            JsonSqlMapping.Entry entry = mapping.field(resolved.logical, logicalField);
            if (entry == null) {
                throw new JsonSqlException("未登记的逻辑字段: " + logicalTable + "." + logicalField);
            }
            if (!entry.queryable()) {
                throw new JsonSqlException("字段不允许作为条件: " + logicalTable + "." + logicalField);
            }
            return resolved.alias + "." + entry.physical();
        }

        /**
         * 解析写列名（校验可写性）。
         *
         * @param scope 作用域
         * @param name  逻辑列名
         * @param writable 是否需要写权限
         * @return 物理列名
         */
        private String physicalColumn(Scope scope, String name, boolean writable) {
            JsonSqlMapping.Entry entry = mapping.field(scope.logical, name);
            if (entry == null) {
                throw new JsonSqlException("未登记的逻辑字段: " + scope.logical + "." + name);
            }
            if (writable && !entry.writable()) {
                throw new JsonSqlException("字段不允许写入: " + name);
            }
            return entry.physical();
        }

        /**
         * 追加绑定参数。
         *
         * @param sb    目标缓冲，null 表示只记录参数
         * @param value 参数值
         */
        private void appendParameter(StringBuilder sb, Object value) {
            if (value instanceof Map<?, ?> || value instanceof List<?>) {
                throw new JsonSqlException("不支持的 SQL 参数类型: " + (value == null ? "null" : value.getClass().getSimpleName()));
            }
            parameters.add(value);
            if (sb != null) {
                sb.append('?');
            }
        }

        /**
         * 提取并校验 @ 控制对象。
         *
         * @param object 表对象
         * @return 控制对象（无 @ 时为空 Map）
         */
        private static Map<String, Object> controlOf(Map<String, Object> object) {
            Object control = object.get("@");
            if (control == null) {
                return Map.of();
            }
            if (!(control instanceof Map<?, ?> raw)) {
                throw new JsonSqlException("@ 必须是对象");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                String key = String.valueOf(entry.getKey());
                if (FORBIDDEN_CONTROL.contains(key.toLowerCase(Locale.ROOT))) {
                    throw new JsonSqlException("业务 JSON 不允许提交 @" + key);
                }
                result.put(key, entry.getValue());
            }
            return result;
        }

        /**
         * 去除控制项并校验键名。
         *
         * @param object 表对象
         * @return 普通字段集合
         */
        private static Map<String, Object> withoutControl(Map<String, Object> object) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : object.entrySet()) {
                if (!"@".equals(entry.getKey())) {
                    result.put(entry.getKey(), entry.getValue());
                }
            }
            return checkKeys(result);
        }

        /**
         * 校验字段名白名单（防止把内部字段或 SQL 片段作为业务字段）。
         *
         * @param fields 字段集合
         * @param <K>    键类型
         * @param <V>    值类型
         * @return 原集合
         */
        private static Map<String, Object> checkKeys(Map<?, ?> fields) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : fields.entrySet()) {
                Object key = entry.getKey();
                if (key == null) {
                    throw new JsonSqlException("字段名不能为 null");
                }
                String text = String.valueOf(key);
                if (text.isBlank() || text.indexOf(';') >= 0 || text.indexOf('\'') >= 0
                        || text.indexOf('"') >= 0 || text.indexOf(' ') >= 0 || text.contains("--")) {
                    throw new JsonSqlException("非法字段名: " + text);
                }
                result.put(text, entry.getValue());
            }
            return result;
        }

        /**
         * 组合两个条件片段。
         *
         * @param first  第一段
         * @param second 第二段
         * @return AND 组合结果
         */
        private static String combine(String first, String second) {
            if (first == null || first.isEmpty()) {
                return second == null ? "" : second;
            }
            if (second == null || second.isEmpty()) {
                return first;
            }
            return "(" + first + ") AND (" + second + ")";
        }

        /**
         * 读取非负整数控制项。
         *
         * @param value 值
         * @param label 字段名
         * @return 整数
         */
        private static int intValue(Object value, String label) {
            if (value instanceof Number number) {
                return number.intValue();
            }
            if (value instanceof String text) {
                try {
                    return Integer.parseInt(text.trim());
                } catch (NumberFormatException ignored) {
                    // 落到统一异常
                }
            }
            throw new JsonSqlException("@." + label + " 必须是非负整数");
        }
    }

    /**
     * 查询作用域：逻辑表、物理表、别名与可见的 JOIN / 子查询作用域。
     */
    private static final class Scope {

        private final String logical;
        private final String physical;
        private final String alias;
        private final String joinSymbol;
        private final List<Scope> joined = new ArrayList<>();
        private final List<Scope> children = new ArrayList<>();

        private Scope(String logical, String physical, String alias, String joinSymbol) {
            this.logical = logical;
            this.physical = physical;
            this.alias = alias;
            this.joinSymbol = joinSymbol;
        }

        private Scope resolve(String logicalTable) {
            if (this.logical.equalsIgnoreCase(logicalTable)) {
                return this;
            }
            for (Scope item : joined) {
                if (item.logical.equalsIgnoreCase(logicalTable)) {
                    return item;
                }
            }
            for (Scope child : children) {
                Scope found = child.resolve(logicalTable);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
    }
}
