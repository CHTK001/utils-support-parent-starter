package com.chua.datasource.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.dialect.Dialect;
import com.chua.common.support.lang.datasource.dialect.Pagination;
import com.chua.common.support.lang.datasource.dialect.ProcedureDefinition;
import com.chua.common.support.lang.datasource.dialect.SqlName;
import com.chua.common.support.lang.datasource.dialect.TriggerDefinition;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.engine.ShardKey;
import com.chua.common.support.lang.datasource.engine.ShardRule;
import com.chua.common.support.lang.datasource.engine.ShardTable;
import com.chua.common.support.lang.datasource.engine.ddl.DdlProvider;
import com.chua.common.support.lang.datasource.engine.executor.SqlExecutor;
import com.chua.common.support.lang.datasource.engine.wrapper.DeleteSql;
import com.chua.common.support.lang.datasource.engine.wrapper.JoinClause;
import com.chua.common.support.lang.datasource.engine.wrapper.LambdaQueryWrapper;
import com.chua.common.support.lang.datasource.engine.wrapper.QuerySql;
import com.chua.common.support.lang.datasource.engine.wrapper.UpdateSql;
import com.chua.common.support.lang.datasource.meta.MetaData;
import com.chua.common.support.converter.Converter;
import com.chua.common.support.reflection.ReflectUtils;
import com.chua.common.support.spi.ServiceProvider;
import com.chua.common.support.utils.StringUtils;
import com.chua.datasource.support.index.IndexManager;
import com.chua.datasource.support.meta.JdbcMetaData;
import com.chua.datasource.support.permission.PermissionManager;
import com.chua.datasource.support.user.DataSourceAware;
import com.chua.datasource.support.user.UserManager;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.sql.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.chua.common.support.lang.datasource.engine.ddl.ColumnDef;
import com.chua.common.support.utils.CollectionUtils;

/**
 * JDBC 引擎基类，提供基于 JDBC 的数据库查询实现。
 *
 * @author CH
 * @since 4.0.0.42
 */
public abstract class JdbcEngine extends AbstractEngine {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(JdbcEngine.class);

    /**
     * 游标分页实验开关的 JVM 系统属性名。
     * <p>启动参数 {@code -Dengine.jdbc.cursor-paging=true} 可让所有 JDBC 引擎实例
     * 默认开启游标分页；实例级开关 {@link #setCursorPagingEnabled(boolean)} 优先级更高。</p>
     */
    public static final String CURSOR_PAGING_PROPERTY = "engine.jdbc.cursor-paging";

    /**
     * 默认 SQL 执行器缓存：{@link JdbcSqlExecutor} 无状态（仅持有引擎与数据源名，
     * 连接在每次执行时获取），可安全共享；懒加载避免重复对象分配。
     */
    private volatile SqlExecutor executorCache;

    /**
     * 执行器缓存对应的数据源名称。默认数据源变更后据此失效缓存，
     * 避免继续用绑定旧数据源的执行器查询新默认数据源。
     */
    private volatile String executorCacheName;

    /**
     * 游标（keyset）分页的实验开关，默认关闭。
     * <p>关闭时全部分页行为与历史版本完全一致（COUNT + LIMIT/OFFSET）；开启后
     * 仅在「确定 ORDER BY + 无 GROUP BY/JOIN + 方言支持标准 LIMIT + 调用方提供游标」
     * 四个条件同时满足时改走 keyset 组装，其余场景仍回退 LIMIT/OFFSET 且不产出游标。</p>
     */
    private volatile boolean cursorPagingEnabled;

    /**
     * 实验开关是否已解析完毕（显式设置或读取过系统属性），避免每页重复读系统属性。
     */
    private volatile boolean cursorPagingResolved;

    /**
     * 开启/关闭游标（keyset）分页实验能力。
     * <p>这是 JDBC 引擎独有配置，不进入 {@link com.chua.common.support.lang.datasource.engine.Engine}
     * 公共契约，非 JDBC 引擎不具备该能力。显式设置为 true/false 后不再读取系统属性
     * {@link #CURSOR_PAGING_PROPERTY}。</p>
     *
     * <p>两种开启方式（实例级优先，其次系统属性，缺省均关闭）：</p>
     * <pre>{@code
     * // 方式一：实例级显式开启（优先级最高，设置后不再读系统属性）
     * JdbcEngine engine = ...;
     * engine.setCursorPagingEnabled(true);
     *
     * // 方式二：JVM 启动参数，对本进程内所有 JDBC 引擎实例生效
     * //   -Dengine.jdbc.cursor-paging=true
     * }</pre>
     *
     * <p>开启后的典型顺序翻页（游标分页只能前进，页码恒传 1）：</p>
     * <pre>{@code
     * Page<Row> page = engine.query(Row.class).orderByAsc("id").page(1, 100);
     * while (page.hasNext()) {
     *     List<Object> cursor = page.getNextCursor();
     *     page = engine.query(Row.class).orderByAsc("id").cursor(cursor).page(1, 100);
     * }
     * }</pre>
     *
     * @param enabled true 表示允许在满足前置条件时分页走游标模式
     * @return 当前引擎实例
     */
    public JdbcEngine setCursorPagingEnabled(boolean enabled) {
        this.cursorPagingEnabled = enabled;
        this.cursorPagingResolved = true;
        return this;
    }

    /**
     * 查询游标（keyset）分页实验能力是否开启。
     * <p>未显式设置时按系统属性 {@link #CURSOR_PAGING_PROPERTY} 解析一次并缓存，
     * 缺省 false，保证历史行为不变。</p>
     *
     * @return true 表示允许游标分页
     */
    public boolean isCursorPagingEnabled() {
        if (!cursorPagingResolved) {
            synchronized (this) {
                if (!cursorPagingResolved) {
                    cursorPagingEnabled = Boolean.parseBoolean(
                            System.getProperty(CURSOR_PAGING_PROPERTY, "false"));
                    cursorPagingResolved = true;
                }
            }
        }
        return cursorPagingEnabled;
    }

    /**
     * 执行新查询
     *
     * @param where where
     * @param args 参数
     * @param clazz clazz
     * @param limit 限制
     * @param offset 偏移量
     * @return 执行新查询的结果
     */
    @Override
    @SuppressWarnings("unchecked")
    protected <T> List<T> executeNewQuery(String where, Object[] args, Class<T> clazz, int limit, int offset) {
        List<T> data = getData(clazz);
        if (!data.isEmpty()) {
            if (where == null || where.trim().isEmpty()) {
                return limitSlice(data, limit, offset);
            }
            MemoryWhereParser parser = new MemoryWhereParser();
            List<Object> paramList = (args != null)
                    ? Arrays.asList(args)
                    : Collections.emptyList();
            var predicate = parser.parse(where, paramList);
            List<T> filtered = data.stream().filter(predicate).toList();
            return limitSlice(filtered, limit, offset);
        }

        List<T> result = Wraps.list();
        EngineDataSource<?> dataSource = getDataSource();
        if (dataSource == null) {
            return result;
        }

        Object source = dataSource.getSource();
        if (!(source instanceof DataSource)) {
            return result;
        }

        String tableName = resolveTableName(clazz);
        StringBuilder fullSql = new StringBuilder("SELECT * FROM ");
        fullSql.append(tableName);
        if (where != null && !where.trim().isEmpty()) {
            fullSql.append(" WHERE ").append(where);
        }
        String finalSql = fullSql.toString();
        if (limit > 0) {
            finalSql = wrapPagination(finalSql, limit, Math.max(offset, 0));
        }

        try (Connection conn = ((DataSource) source).getConnection();
             PreparedStatement ps = conn.prepareStatement(finalSql)) {

            if (args != null) {
                for (int i = 0; i < args.length; i++) {
                    ps.setObject(i + 1, args[i]);
                }
            }

            try (ResultSet rs = ps.executeQuery()) {
                result.addAll(mapEntities(rs, clazz));
            }
        } catch (Exception e) {
            throw new RuntimeException("JDBC query error: " + fullSql, e);
        }

        return result;
    }

    /**
     * 执行完整查询并将 SELECT 列、GROUP BY、ORDER BY、LIMIT/OFFSET 全部下推到数据库。
     * <p>
     * 引擎内存存储（{@link #store(String, List)}）中存在该实体数据时，回退到内存
     * 过滤/排序/分页链路，与历史行为保持一致；否则构建完整 SQL 走 JDBC 物理执行，
     * 避免把全表数据加载到 JVM 后再内存排序截断。
     * </p>
     *
     * @param sql 查询 SQL 信息
     * @param <T> 实体类型
     * @return 查询结果
     */
    @Override
    protected <T> List<T> executeQueryFull(QuerySql<T> sql) {
        // 有 JOIN 时内存链路无法完成跨表关联，即使实体有内存存储数据也强制走 JDBC 执行
        if (sql.hasJoins()) {
            String fullSql = buildSelectSql(sql, true);
            return executeNativeQuery(fullSql, mergedParams(sql, true), sql.entityClass());
        }
        // 内存存储中存在数据时走内存链路（executeNewQuery 内存分支 + 内存排序/分页后处理）
        List<T> memoryData = getData(sql.entityClass());
        if (CollectionUtils.isNotEmpty(memoryData)) {
            return super.executeQueryFull(sql);
        }
        String fullSql = buildSelectSql(sql, true);
        return executeNativeQuery(fullSql, mergedParams(sql, true), sql.entityClass());
    }

    /**
     * 合并 WHERE、游标、HAVING 参数为按占位符顺序排列的绑定数组。
     *
     * <p>顺序必须与 {@code buildSelectSql} 的渲染顺序一致：
     * 先 WHERE 已有参数，再 keyset 游标谓词参数，最后 HAVING 参数
     * （COUNT 查询不渲染游标谓词，此时传 {@code includeCursor=false}）。</p>
     *
     * @param sql           查询 SQL 信息
     * @param includeCursor 是否允许追加游标参数（与 {@code buildSelectSql} 是否渲染游标谓词同口径）
     * @param <T>           实体类型
     * @return 参数数组
     */
    private <T> Object[] mergedParams(QuerySql<T> sql, boolean includeCursor) {
        List<Object> all = Wraps.list(sql.params());
        // 与 buildSelectSql 同口径：只有真正渲染了游标谓词才追加游标参数
        if (includeCursor && keysetApplicable(sql)) {
            all.addAll(cursorParams(sql));
        }
        if (sql.hasHaving()) {
            all.addAll(sql.havingParams());
        }
        return all.toArray(new Object[0]);
    }

    /**
     * 基于 JDBC 执行查询并映射结果为实体列表。
     *
     * @param fullSql 完整 SQL 语句
     * @param args    WHERE 参数（与占位符顺序一致）
     * @param clazz   实体类类型
     * @param <T>     实体类型
     * @return 实体列表，数据源缺失或非 JDBC 时返回空列表
     */
    private <T> List<T> executeNativeQuery(String fullSql, Object[] args, Class<T> clazz) {
        List<T> result = Wraps.list();
        EngineDataSource<?> dataSource = getDataSource();
        if (dataSource == null) {
            return result;
        }
        Object source = dataSource.getSource();
        if (!(source instanceof DataSource ds)) {
            return result;
        }
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement(fullSql)) {
            if (args != null) {
                for (int i = 0; i < args.length; i++) {
                    ps.setObject(i + 1, args[i]);
                }
            }
            try (ResultSet rs = ps.executeQuery()) {
                result.addAll(mapEntities(rs, clazz));
            }
        } catch (Exception e) {
            throw new RuntimeException("JDBC query error: " + fullSql, e);
        }
        return result;
    }

    /**
     * 根据查询 SQL 信息构建完整 SELECT 语句。
     * <p>子句顺序：SELECT 列 → FROM 表 → JOIN → WHERE → GROUP BY → HAVING → ORDER BY → 分页。
     * 参数值不内联，仍以 {@code ?} 占位符由 PreparedStatement 绑定；
     * 列名、表名与 ON 条件来自 Lambda 解析或调用方编写的受控片段。</p>
     *
     * @param sql                   查询 SQL 信息
     * @param includeOrderAndPaging 是否包含 ORDER BY 与分页子句（COUNT 包装时传 false）
     * @param <T>                   实体类型
     * @return 完整 SELECT 语句
     */
    private <T> String buildSelectSql(QuerySql<T> sql, boolean includeOrderAndPaging) {
        return buildSelectSql(sql, includeOrderAndPaging, null);
    }

    /**
     * 根据查询 SQL 信息构建完整 SELECT 语句（支持投影覆盖）。
     *
     * @param sql                   查询 SQL 信息
     * @param includeOrderAndPaging 是否包含 ORDER BY 与分页子句
     * @param projectionOverride    SELECT 投影覆盖片段（如 COUNT(*)），null 时按常规规则计算投影
     * @param <T>                   实体类型
     * @return 完整 SELECT 语句
     */
    private <T> String buildSelectSql(QuerySql<T> sql, boolean includeOrderAndPaging, String projectionOverride) {
        String tableName = resolveTableName(sql.entityClass());
        // keyset（游标）谓词：仅「SELECT 场景 + 开关开启 + 调用方给了游标 + 有 ORDER BY +
        // 无 GROUP BY/JOIN + 方言支持 LIMIT」时才生效，其余情况一律回退 LIMIT/OFFSET
        String cursorPredicate = (includeOrderAndPaging && keysetApplicable(sql)) ? buildCursorPredicate(sql) : null;
        StringBuilder sb = new StringBuilder("SELECT ");
        if (projectionOverride != null) {
            sb.append(projectionOverride);
        } else {
            List<String> columns = sql.selectColumns();
            if (CollectionUtils.isNotEmpty(columns)) {
                sb.append(String.join(", ", columns));
            } else if (sql.hasGroupBy()) {
                // 有 GROUP BY 但无显式投影列时，只选择分组列，兼容 ONLY_FULL_GROUP_BY 严格模式
                sb.append(sql.groupByColumn());
            } else {
                sb.append('*');
            }
        }
        sb.append(" FROM ").append(tableName);
        // 渲染 JOIN 关联子句：类型 + 目标表[别名] + ON 条件
        if (sql.joins() != null) {
            for (JoinClause join : sql.joins()) {
                sb.append(" ").append(join.joinType()).append(" JOIN ")
                        .append(join.renderTable()).append(" ON ").append(join.onCondition());
            }
        }
        if (cursorPredicate != null) {
            // 游标谓词必须与调用方条件同时成立；已有 WHERE 时加括号保证 AND 优先级
            sb.append(" WHERE ");
            if (sql.hasWhere()) {
                // 游标谓词本身是 OR 链，必须再包一层括号，否则 (where) AND (a>?) OR (...) 会把
                // 调用方条件当成第一个 OR 分支（SQL 中 AND 优先级高于 OR）
                sb.append('(').append(sql.whereClause()).append(") AND (").append(cursorPredicate).append(')');
            } else {
                sb.append(cursorPredicate);
            }
        } else if (sql.hasWhere()) {
            sb.append(" WHERE ").append(sql.whereClause());
        }
        if (sql.hasGroupBy()) {
            sb.append(" GROUP BY ").append(sql.groupByColumn());
        }
        if (sql.hasHaving()) {
            sb.append(" HAVING ").append(sql.havingClause());
        }
        String coreSql = sb.toString();
        if (includeOrderAndPaging && sql.hasOrderBy()) {
            coreSql = coreSql + " ORDER BY " + String.join(", ", sql.orderBys());
        }
        if (includeOrderAndPaging && sql.limit() > 0) {
            // 游标分页语义是「从键值之后取 limit 行」，偏移恒为 0，忽略页码推导出的深偏移
            coreSql = wrapPagination(coreSql, sql.limit(), cursorPredicate != null ? 0 : sql.offset());
        }
        return coreSql;
    }

    /**
     * 判断本次查询能否使用 keyset（游标）分页。
     *
     * <p>五个前置条件缺一不可：实验开关开启、调用方提供游标键值、有 ORDER BY、
     * 无 GROUP BY/JOIN（分组/关联下「上一页末行键」不代表结果集顺序位置）、
     * 方言支持标准 LIMIT 语法。任一不满足就回退 LIMIT/OFFSET，保证与历史行为一致。</p>
     *
     * @param sql 查询 SQL 信息
     * @param <T> 实体类型
     * @return true 表示可用游标谓词替代 OFFSET
     */
    private <T> boolean keysetApplicable(QuerySql<T> sql) {
        if (!sql.hasCursor()) {
            return false;
        }
        return cursorPredicateSupported(sql);
    }

    /**
     * 判断查询形态本身是否允许使用游标谓词（不考虑调用方是否已给游标）。
     *
     * <p>与 {@link #keysetApplicable} 的差别：这里不看 {@code hasCursor()}，因为
     * 「本页是否该产出下一页游标」必须在第一页（尚无游标）时就能判定——
     * 第一页拿不到游标的话，游标链路根本起不来。</p>
     *
     * @param sql 查询 SQL 信息
     * @param <T> 实体类型
     * @return true 表示该查询可用游标谓词替代 OFFSET
     */
    private <T> boolean cursorPredicateSupported(QuerySql<T> sql) {
        if (!isCursorPagingEnabled() || !sql.hasOrderBy()) {
            return false;
        }
        if (sql.hasGroupBy() || sql.hasJoins()) {
            return false;
        }
        Dialect d = dialect();
        return d == null || d.supportsLimit();
    }

    /**
     * 由 ORDER BY 键与游标键值构造 keyset 谓词。
     *
     * <p>多列排序按字典序展开为「前 N-1 列相等 AND 第 N 列严格大于/小于」的 OR 链，
     * 例：{@code (a > ?) OR (a = ? AND b < ?)}（a 升序、b 降序）。
     * 参数占位符顺序与 {@link #cursorParams(QuerySql)} 严格一致。</p>
     *
     * @param sql 查询 SQL 信息（{@link #keysetApplicable} 已返回 true）
     * @param <T> 实体类型
     * @return keyset 谓词（{@code ?} 占位符，不含 WHERE 关键字）
     */
    private static <T> String buildCursorPredicate(QuerySql<T> sql) {
        List<String> orderBys = sql.orderBys();
        List<Object> values = sql.cursorValues();
        StringBuilder predicate = new StringBuilder();
        for (int i = 0; i < orderBys.size() && i < values.size(); i++) {
            String[] parts = orderBys.get(i).trim().split("\\s+");
            String column = parts[0];
            boolean desc = parts.length > 1 && "DESC".equalsIgnoreCase(parts[1]);
            if (i > 0) {
                predicate.append(" OR ");
            }
            predicate.append('(');
            for (int j = 0; j < i; j++) {
                predicate.append(orderBys.get(j).trim().split("\\s+")[0]).append(" = ? AND ");
            }
            predicate.append(column).append(desc ? " < ?" : " > ?").append(')');
        }
        return predicate.toString();
    }

    /**
     * 按占位符顺序排列的游标绑定参数（与 {@link #buildCursorPredicate} 一一对应）。
     *
     * @param sql 查询 SQL 信息
     * @param <T> 实体类型
     * @return 游标参数列表，无游标时为空列表
     */
    private static <T> List<Object> cursorParams(QuerySql<T> sql) {
        List<Object> params = Wraps.list();
        if (sql.cursorValues() == null) {
            return params;
        }
        List<String> orderBys = sql.orderBys();
        for (int i = 0; i < orderBys.size() && i < sql.cursorValues().size(); i++) {
            // 每个 OR 分组内：前 i 个键做等值比较，第 i 个键做严格比较，共 i+1 个占位符
            for (int j = 0; j < i; j++) {
                params.add(sql.cursorValues().get(j));
            }
            params.add(sql.cursorValues().get(i));
        }
        return params;
    }

    /**
     * 为 SQL 追加分页子句。
     * <p>无方言或方言支持标准 LIMIT 语法（MySQL/PostgreSQL/H2/SQLite 等）时，
     * 直接追加 {@code LIMIT n OFFSET m}，任意偏移量均合法；
     * 方言不支持 LIMIT（SQL Server/Oracle 等）时统一走
     * {@link Dialect#processSql(String, Pagination)} 方言分页，
     * 其翻页模型只有页码/页大小，偏移量非页对齐无法表达，显式抛出异常。</p>
     *
     * @param coreSql 不含分页的 SQL
     * @param limit   返回行数上限
     * @param offset  偏移行数
     * @return 带分页子句的 SQL
     */
    private String wrapPagination(String coreSql, int limit, int offset) {
        Dialect d = dialect();
        if (d == null || d.supportsLimit()) {
            return coreSql + " LIMIT " + limit + " OFFSET " + offset;
        }
        if (offset % limit == 0) {
            Pagination pagination = new Pagination()
                    .setPageNum(offset / limit + 1)
                    .setPageSize(limit);
            return d.processSql(coreSql, pagination);
        }
        throw new UnsupportedOperationException("当前方言（" + d.protocol()
                + "）不支持任意偏移分页，offset 必须是 limit 的整数倍: limit=" + limit + ", offset=" + offset);
    }

    /**
     * 将 JDBC 结果集反射映射为实体列表。
     *
     * @param rs    已执行的结果集
     * @param clazz 实体类类型
     * @param <T>   实体类型
     * @return 实体列表
     * @throws Exception 反射实例化或读取结果集失败时抛出
     */
    @SuppressWarnings("unchecked")
    private <T> List<T> mapEntities(ResultSet rs, Class<T> clazz) throws Exception {
        List<T> result = Wraps.list();
        ResultSetMetaData metaData = rs.getMetaData();
        int columnCount = metaData.getColumnCount();
        while (rs.next()) {
            // 统一走 ReflectUtils 实例化，避免原生反射
            T instance = ReflectUtils.instantiate(clazz);
            for (int i = 1; i <= columnCount; i++) {
                String columnName = metaData.getColumnLabel(i);
                if (StringUtils.isEmpty(columnName)) {
                    columnName = metaData.getColumnName(i);
                }
                Object value = rs.getObject(i);
                setFieldValue(instance, columnName, value);
            }
            result.add(instance);
        }
        return result;
    }

    /**
     * JDBC 引擎支持物理分页：默认数据源为 JDBC 数据源且实体无内存存储数据时返回 true。
     *
     * @param entityClass 实体类类型
     * @return true 表示走 COUNT + 分页 SQL 的物理分页
     */
    @Override
    protected boolean supportsNativePaging(Class<?> entityClass) {
        // 内存存储中存在数据时回退内存分页，保证 store() 语义不被绕过
        List<?> memoryData = getData(entityClass);
        if (CollectionUtils.isNotEmpty(memoryData)) {
            return false;
        }
        EngineDataSource<?> ds = getDataSource();
        return ds != null && ds.getSource() instanceof DataSource;
    }

    /**
     * 计算下一页游标（keyset）键值。
     * <p>取本页末行的 ORDER BY 键值；仅当本页已满（说明可能还有下一页）且全部键值
     * 非空时返回，否则返回 null 让调用方停在末页。键值顺序与 ORDER BY 严格一致，
     * 可直接回传给 {@code LambdaQueryWrapper#cursor(List)}。</p>
     *
     * @param wrapper  查询包装器
     * @param records  当前页数据
     * @param pageSize 每页条数
     * @param <T>      实体类型
     * @return 下一页游标键值，null 表示无下一页
     */
    @Override
    protected <T> List<Object> computeNextCursor(LambdaQueryWrapper<T> wrapper, List<T> records, int pageSize) {
        if (records == null || pageSize <= 0 || records.size() < pageSize) {
            return null;
        }
        QuerySql<T> sql = wrapper.buildSql();
        List<String> orderBys = sql.orderBys();
        if (CollectionUtils.isEmpty(orderBys)) {
            return null;
        }
        // 与 buildSelectSql 的 keyset 判定同口径：开关关闭 / GROUP BY / JOIN / 方言无 LIMIT
        // 时本页不是按游标谓词取的数，给出游标会在下一页造成重复或漏行
        if (!cursorPredicateSupported(sql)) {
            return null;
        }
        T last = records.get(records.size() - 1);
        List<Object> cursor = Wraps.list();
        for (int i = 0; i < orderBys.size(); i++) {
            Object value = orderValue(last, orderBys.get(i));
            // 空键值无法用 > / < 表达（SQL NULL 比较恒为 UNKNOWN），整页放弃游标
            if (value == null) {
                return null;
            }
            cursor.add(value);
        }
        return cursor;
    }

    /**
     * 读取实体在某个 ORDER BY 项上的键值。
     *
     * <p>{@code orderBys} 的格式为 {@code "列名 ASC"} / {@code "列名 DESC"}（由
     * {@code AbstractLambdaWrapper} 生成）。列名转实体字段的映射交给
     * {@link EntityFieldMapper}（与结果集列名映射同一套规则），因此
     * {@code user_id} → {@code userId}、{@code ID} → {@code id} 都能取到。</p>
     *
     * @param entity  实体实例
     * @param orderBy 排序项（{@code "列名 ASC|DESC"}）
     * @return 键值，取不到时返回 null
     */
    private static Object orderValue(Object entity, String orderBy) {
        if (orderBy == null || orderBy.trim().isEmpty()) {
            return null;
        }
        String[] parts = orderBy.trim().split("\\s+");
        return MethodCache.getValue(entity, EntityFieldMapper.toCamelCase(parts[0]));
    }

    /**
     * 当前引擎是否具备游标（keyset）分页能力。
     * <p>仅当实验开关 {@link #isCursorPagingEnabled()} 开启且默认数据源是 JDBC
     * 数据源时返回 true；调用方据此决定是否读取 {@code Page#getNextCursor()}。</p>
     *
     * @return true 表示可用游标分页
     */
    @Override
    public boolean supportsCursorPaging() {
        if (!isCursorPagingEnabled()) {
            return false;
        }
        EngineDataSource<?> ds = getDataSource();
        return ds != null && ds.getSource() instanceof DataSource;
    }

    /**
     * 执行 COUNT 查询统计总行数，用于物理分页的 total。
     * <p>将不含 ORDER BY/分页的查询包装为
     * {@code SELECT COUNT(*) FROM (...查询...) t_count} 执行，
     * JOIN 与 HAVING 子句随子查询一并下推，
     * 参数绑定顺序与原始占位符保持一致（WHERE 参数在前，HAVING 参数在后）。</p>
     *
     * @param wrapper 查询包装器（不含分页参数）
     * @param <T>     实体类型
     * @return 总行数
     */
    @Override
    protected <T> long executeCount(LambdaQueryWrapper<T> wrapper) {
        QuerySql<T> sql = wrapper.buildSql();
        String countSql;
        if (sql.hasJoins() && !sql.hasSelect() && !sql.hasGroupBy()) {
            // JOIN 且无显式投影、无分组时不能包 SELECT * 子查询（多表同名列导致
            // Duplicate column name 错误），改为 COUNT(*) 直连 JOIN 语句
            countSql = buildSelectSql(sql, false, "COUNT(*)");
        } else {
            String baseSql = buildSelectSql(sql, false);
            // baseSql 由 buildSelectSql 内部生成（表/列名来自实体元数据，值已 ? 参数化），无外部输入
            countSql = "SELECT COUNT(*) FROM (" + baseSql + ") t_count";
        }
        try (Connection conn = getJdbcConnection();
             PreparedStatement ps = conn.prepareStatement(countSql)) {
            // COUNT 不计游标过滤：total 必须是「全部条件命中行数」，否则游标翻页会把总数越算越小
            Object[] params = mergedParams(sql, false);
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception e) {
            throw new RuntimeException("执行 COUNT 查询失败: " + countSql, e);
        }
    }

    /**
     * 对内存数据执行 限制/偏移量 截取，dialect 不支持物理分页时的兜底实现。
     * @param data 数据
     * @param limit 限制
     * @param offset 偏移量
     * @return 限制slice的结果
     */
    private static <T> List<T> limitSlice(List<T> data, int limit, int offset) {
        if (limit <= 0 && offset <= 0) {
            return data;
        }
        int from = Math.min(offset, data.size());
        int to = limit > 0 ? Math.min(from + limit, data.size()) : data.size();
        if (from >= data.size()) {
            return Collections.emptyList();
        }
        return Wraps.list(data.subList(from, to));
    }

    /**
     * 设置字段值。
     *
     * <p>委托给 {@link EntityFieldMapper}：结果集列名的大小写/下划线差异（H2 返回大写
     * {@code ID}、PG 返回小写 {@code id}、Oracle 返回 {@code DEPT_ID}）统一在那里处理。
     * 与 {@link JdbcReactorEngine}（R2DBC 链路）共用同一份规则，避免只修好其中一条链路。</p>
     *
     * @param instance instance
     * @param columnName column名称
     * @param value 值
     */
    private static <T> void setFieldValue(T instance, String columnName, Object value) {
        EntityFieldMapper.setFieldValue(instance, columnName, value);
    }

    // ==================== 执行器 / 方言 ====================

    // ==================== 分表（逻辑表 → 物理表扇出） ====================

    /**
     * JDBC 引擎默认支持分表：已注册规则才扇出，未注册回退单表直查/直写。
     */
    @Override
    public boolean supportsSharding() {
        return true;
    }

    /**
     * 分表条件查询：按时间区间扇出到各物理表，合并后按 orderBy 排序并截断 limit。
     *
     * <p>每片下推 {@code LIMIT limit}（无 orderBy 时下推片内全量再内存截断）；
     * 物理表不存在时跳过该片（新逻辑表首日读空是预期，不是错误）。
     * 未注册规则时退化为逻辑表直查。</p>
     */
    @Override
    public List<Map<String, Object>> shardedQuery(String logicTable, java.time.LocalDateTime from,
                                                      java.time.LocalDateTime to, String orderBy,
                                                      int limit, Object... params) {
        ShardRule rule = shardRuleOf(logicTable);
        String safeLogic = SqlName.check(logicTable, "逻辑表名");
        if (rule == null) {
            String sql = "SELECT * FROM " + safeLogic
                    + (orderBy == null || orderBy.isBlank() ? "" : " ORDER BY " + SqlName.check(orderBy, "排序列"))
                    + (limit > 0 ? " LIMIT " + limit : "");
            return querySql(sql, params);
        }
        List<ShardTable> shards = readShards(rule, from, to);
        List<Map<String, Object>> merged = Wraps.list();
        for (ShardTable shard : shards) {
            String physical = SqlName.check(shard.tableName(), "物理表名");
            if (!tableExists(physical)) {
                continue;
            }
            String orderCol = orderBy == null || orderBy.isBlank() ? rule.column() : orderBy;
            String sql = "SELECT * FROM " + physical
                    + " ORDER BY " + SqlName.check(orderCol, "排序列")
                    + (limit > 0 ? " LIMIT " + limit : "");
            merged.addAll(querySql(sql, params));
        }
        // 多片合并：按 orderBy 列升序稳定排序（同值保持片序），再截断到 limit
        String sortCol = (orderBy == null || orderBy.isBlank() ? rule.column() : orderBy).toLowerCase(java.util.Locale.ROOT);
        merged.sort((a, b) -> compareValues(a.get(sortCol), b.get(sortCol)));
        if (limit > 0 && merged.size() > limit) {
            return Wraps.list(merged.subList(0, limit));
        }
        return merged;
    }

    /**
     * 分表计数：各片 {@code COUNT(*)} 求和；未注册规则退化为单表计数。
     */
    @Override
    public long shardedCount(String logicTable, java.time.LocalDateTime from,
                              java.time.LocalDateTime to) {
        ShardRule rule = shardRuleOf(logicTable);
        String safeLogic = SqlName.check(logicTable, "逻辑表名");
        if (rule == null) {
            Object v = queryValue("SELECT COUNT(*) FROM " + safeLogic);
            return v instanceof Number n ? n.longValue() : 0L;
        }
        List<ShardTable> shards = readShards(rule, from, to);
        long total = 0;
        for (ShardTable shard : shards) {
            String physical = SqlName.check(shard.tableName(), "物理表名");
            if (!tableExists(physical)) {
                continue;
            }
            Object v = queryValue("SELECT COUNT(*) FROM " + physical);
            if (v instanceof Number n) {
                total += n.longValue();
            }
        }
        return total;
    }

    /**
     * 分表写入：按行内分片列值路由，缺列直接拒绝（不猜片），物理表不存在时自动补建。
     *
     * @param logicTable 逻辑表名（必须已注册规则；未注册退化为单表直写）
     * @param rows       行数据，分片列缺失或为空即拒绝整批
     */
    @Override
    public int shardedInsert(String logicTable, List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        ShardRule rule = shardRuleOf(logicTable);
        String safeLogic = SqlName.check(logicTable, "逻辑表名");
        if (rule == null) {
            return executeInsertToTable(safeLogic, rows);
        }
        String column = SqlName.check(rule.column(), "分片列");
        java.util.Map<String, List<Map<String, Object>>> byTable = new java.util.LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object shardValue = row.get(column);
            // 行键大小写不敏感地再找一次（调用方可能传 INGEST_TIME 等大写列名）
            if (shardValue == null) {
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    if (e.getKey() != null && e.getKey().equalsIgnoreCase(column)) {
                        shardValue = e.getValue();
                        break;
                    }
                }
            }
            if (shardValue == null) {
                throw new IllegalArgumentException("分表写入缺少分片列「" + column + "」的值: " + row.keySet());
            }
            String physical = SqlName.check(rule.tableNameOf(shardValue), "物理表名");
            byTable.computeIfAbsent(physical, k -> Wraps.list()).add(row);
        }
        int affected = 0;
        for (Map.Entry<String, List<Map<String, Object>>> e : byTable.entrySet()) {
            ensureShardTable(e.getKey(), e.getValue());
            affected += executeInsertToTable(e.getKey(), e.getValue());
        }
        return affected;
    }

    /**
     * 确保区间内物理分片表存在。时间型按区间枚举建表，数值型按首行键值落点建表（无行时只建当前片）。
     */
    @Override
    public java.util.Set<String> ensureShardTables(String logicTable, java.time.LocalDateTime from,
                                                    java.time.LocalDateTime to) {
        ShardRule rule = shardRuleOf(logicTable);
        if (rule == null) {
            throw new IllegalStateException("逻辑表未注册分表规则: " + logicTable);
        }
        List<ShardTable> shards = rule.key().isTimeBased()
                ? rule.tablesBetween(from, to)
                : rule.tablesForNumberRange(null, null);
        java.util.Set<String> created = new java.util.LinkedHashSet<>();
        for (ShardTable shard : shards) {
            String physical = SqlName.check(shard.tableName(), "物理表名");
            ensureShardTable(physical, null);
            created.add(physical);
        }
        return created;
    }

    /**
     * 读取时要扫的物理分片。
     *
     * <p>两端都有界时按 {@link ShardRule#tablesBetween} 枚举；任一端为空表示
     * “全部已建分片”而不是“当天一片”，否则跨天后的历史事件会被当前日期枚举挡住，
     * 按「受理时刻 ≤ T」的时间旅行读也会恒空。开放端扫到已存物理表后，精确的时间窗
     * 由上层内存过滤收口。数值分片没有可枚举上界，同样只扫已存在物理表。</p>
     */
    private List<ShardTable> readShards(ShardRule rule, java.time.LocalDateTime from, java.time.LocalDateTime to) {
        if (rule.key().isTimeBased()) {
            if (from != null && to != null) {
                return rule.tablesBetween(from, to);
            }
            List<ShardTable> existing = existingTimeShards(rule);
            return existing.isEmpty() ? rule.tablesBetween(from, to) : existing;
        }
        return existingNumberShards(rule);
    }

    /** 扫 JDBC 元数据里已存在的本逻辑表时间分片（大小写不敏感，按后缀时间升序）。 */
    private List<ShardTable> existingTimeShards(ShardRule rule) {
        java.util.TreeMap<String, String> bySuffix = new java.util.TreeMap<>();
        for (String table : existingTables()) {
            String suffix = shardSuffixOf(rule.logicTable(), table);
            if (suffix != null) {
                bySuffix.putIfAbsent(suffix, table);
            }
        }
        List<ShardTable> shards = Wraps.list();
        for (Map.Entry<String, String> e : bySuffix.entrySet()) {
            shards.add(new ShardTable(e.getValue(), e.getKey(), null, null, null, null));
        }
        return shards;
    }

    /** 扫 JDBC 元数据里已存在的本逻辑表数值分片（按片号升序）。 */
    private List<ShardTable> existingNumberShards(ShardRule rule) {
        java.util.TreeMap<Long, String> byIndex = new java.util.TreeMap<>();
        for (String table : existingTables()) {
            String suffix = shardSuffixOf(rule.logicTable(), table);
            if (suffix == null) {
                continue;
            }
            // 后缀经 ShardRule.numberSuffix 编码：负片为 n+绝对值，不能按裸数字解析，
            // 否则 num_event_n1 会被当成非数值表跳过、负数行读不到。
            Long idx = ShardRule.parseNumberSuffix(suffix);
            if (idx == null) {
                continue;
            }
            byIndex.put(idx, table);
        }
        List<ShardTable> shards = Wraps.list();
        for (Map.Entry<Long, String> e : byIndex.entrySet()) {
            long from = e.getKey() * rule.shardSize();
            shards.add(new ShardTable(e.getValue(), ShardRule.numberSuffix(e.getKey()), null, null, from, from + rule.shardSize()));
        }
        return shards;
    }

    /** 枚举当前数据源的全部物理表名（保留数据库返回的原大小写，后续校验照旧）。 */
    private List<String> existingTables() {
        List<String> tables = Wraps.list();
        try (Connection conn = getJdbcConnection()) {
            java.sql.DatabaseMetaData meta = conn.getMetaData();
            String catalog = conn.getCatalog();
            String schema = conn.getSchema();
            try (ResultSet rs = meta.getTables(catalog, schema, null, new String[]{"TABLE"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && !name.isBlank()) {
                        tables.add(name);
                    }
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("枚举已存在分片表失败", e);
        }
        return tables;
    }

    /** 从物理表名提取分片后缀；不属于该逻辑表或后缀不合法时返回 null。 */
    private String shardSuffixOf(String logicTable, String physicalTable) {
        String prefix = logicTable + "_";
        if (physicalTable.length() <= prefix.length()
                || !physicalTable.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return null;
        }
        String suffix = physicalTable.substring(prefix.length());
        return suffix.isBlank() ? null : suffix;
    }

    /** 物理表是否存在（走 JDBC 元数据，不依赖方言）。 */
    private boolean tableExists(String physicalTable) {
        try (Connection conn = getJdbcConnection()) {
            java.sql.DatabaseMetaData meta = conn.getMetaData();
            String catalog = conn.getCatalog();
            String schema = conn.getSchema();
            String[] types = {"TABLE"};
            // H2 等库把未加引号标识符折叠为大写，按原样（小写后缀）查恒假；
            // 先按原样、再大写/小写候选精确查，都未命中才全表大小写不敏感比对。
            String[] candidates = {
                    physicalTable,
                    physicalTable.toUpperCase(java.util.Locale.ROOT),
                    physicalTable.toLowerCase(java.util.Locale.ROOT)
            };
            for (String candidate : candidates) {
                try (ResultSet rs = meta.getTables(catalog, schema, candidate, types)) {
                    if (rs.next()) {
                        return true;
                    }
                }
            }
            try (ResultSet rs = meta.getTables(catalog, schema, null, types)) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && name.equalsIgnoreCase(physicalTable)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            throw new RuntimeException("检查分片表是否存在失败: " + physicalTable, e);
        }
    }

    /**
     * 幂等补建一张物理分片表：结构由样本行字段推导（全字段循环建表）。
     *
     * <p>样本行为 null 时用逻辑表结构兜底：优先 {@code LIKE 逻辑表}，逻辑表不存在时
     * 建一张最小表（仅分片列 + seq），后续写入会因列缺失明确报错而不是静默丢列。</p>
     */
    private void ensureShardTable(String physicalTable, List<Map<String, Object>> sampleRows) {
        if (tableExists(physicalTable)) {
            return;
        }
        String ddl = buildCreateTableDdl(physicalTable, sampleRows);
        try (Connection conn = getJdbcConnection(); Statement st = conn.createStatement()) {
            st.execute(ddl);
        } catch (Exception e) {
            throw new RuntimeException("补建分片表失败: " + physicalTable + "（" + ddl + "）", e);
        }
    }

    /** 由样本行（或逻辑表）拼 CREATE TABLE IF NOT EXISTS（H2/MySQL 通用列型）。 */
    private String buildCreateTableDdl(String physicalTable, List<Map<String, Object>> sampleRows) {
        String safe = SqlName.check(physicalTable, "物理表名");
        List<String> cols = Wraps.list();
        if (sampleRows != null && !sampleRows.isEmpty()) {
            for (Map<String, Object> row : sampleRows) {
                for (String c : row.keySet()) {
                    if (!cols.contains(c)) {
                        cols.add(c);
                    }
                }
            }
        }
        if (cols.isEmpty()) {
            cols.add("seq");
            cols.add("ingest_time");
        }
        StringBuilder sb = new StringBuilder("CREATE TABLE IF NOT EXISTS ").append(safe).append(" (");
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(SqlName.checkSimple(cols.get(i), "列名")).append(" ");
            sb.append(sqlTypeOf(sampleRows, cols.get(i)));
        }
        return sb.append(")").toString();
    }

    /** 按样本值类型选列型（H2/MySQL 都可用的保守映射）。 */
    private static String sqlTypeOf(List<Map<String, Object>> sampleRows, String column) {
        Object v = null;
        if (sampleRows != null) {
            for (Map<String, Object> row : sampleRows) {
                Object cand = row.get(column);
                if (cand == null) {
                    for (Map.Entry<String, Object> e : row.entrySet()) {
                        if (e.getKey() != null && e.getKey().equalsIgnoreCase(column)) {
                            cand = e.getValue();
                            break;
                        }
                    }
                }
                if (cand != null) {
                    v = cand;
                    break;
                }
            }
        }
        if (v instanceof Number) {
            return "BIGINT";
        }
        if (v instanceof Boolean) {
            return "BOOLEAN";
        }
        if (v instanceof java.time.LocalDateTime || v instanceof java.sql.Timestamp || v instanceof java.util.Date) {
            return "TIMESTAMP";
        }
        if (v instanceof byte[]) {
            return "BLOB";
        }
        return "TEXT";
    }

    /** 合并排序比较：null 在前；同类型走 Comparable，否则按字符串。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static int compareValues(Object a, Object b) {
        if (a == b) {
            return 0;
        }
        if (a == null) {
            return -1;
        }
        if (b == null) {
            return 1;
        }
        if (a instanceof Comparable && b instanceof Comparable && a.getClass().isInstance(b)) {
            return ((Comparable) a).compareTo(b);
        }
        return String.valueOf(a).compareTo(String.valueOf(b));
    }

    // ==================== 执行器 / 方言 ====================

    /**
     * 获取指定数据源的 SQL 执行器，非 JDBC 数据源返回 空。
     *
     * @param n 数据源名称
     * @return SQL 执行器
     */
    @Override
    public SqlExecutor getExecutor(String n) {
        EngineDataSource<?> ds = getDataSource(n);
        if (ds == null || !(ds.getSource() instanceof DataSource)) {
            return null;
        }
        // 执行器必须绑定到被查询的数据源：JdbcSqlExecutor 每次执行都要重新取连接，
        // 只传引擎会让它固定走默认数据源，对命名数据源的查询/写入会打到错误库。
        return new JdbcSqlExecutor(this, n);
    }

    /**
     * 获取默认数据源的 SQL 执行器，非 JDBC 数据源返回 空。
     *
     * <p>{@link JdbcSqlExecutor} 无状态（仅持有引擎与数据源名，连接在每次执行时获取），
     * 同一数据源上可安全复用同一实例，此处做一次懒加载缓存：
     * 首次调用后不再重复走数据源查找与对象分配。缓存按数据源名绑定，
     * 默认数据源名变更后自动失效重建，避免查询/写入打到旧数据源。</p>
     *
     * @return SQL 执行器
     */
    @Override
    public SqlExecutor getExecutor() {
        String name = getDefaultDataSourceName();
        SqlExecutor cached = executorCache;
        if (cached != null && name != null && name.equals(executorCacheName)) {
            return cached;
        }
        synchronized (this) {
            if (executorCache == null || name == null || !name.equals(executorCacheName)) {
                executorCache = getExecutor(name);
                executorCacheName = name;
            }
            return executorCache;
        }
    }

    /**
     * 批量执行同一条语句，仅参数不同。
     *
     * <p>覆写接口默认的逐条执行实现：JDBC 引擎走 {@link JdbcSqlExecutor#batch}，
     * 一条连接上一次 {@code addBatch / executeBatch} 提交，避免逐条网络往返与
     * 逐条事务开销。空参数列表与接口默认实现一致，直接返回空数组，不触发拦截器。</p>
     *
     * <p>拦截器包裹沿用 {@link #interceptUpdate} 的语义，以语句为粒度回调一次
     * {@code beforeUpdate / afterUpdate}：参数反映首组参数，afterUpdate 的
     * 受影响行数取批量结果最后一个非 SUCCESS_NO_INFO 值（驱动按批汇总时
     * 常为 {@code SUCCESS_NO_INFO}，取末值可保留真实计数）。</p>
     *
     * @param ql          语句模板
     * @param batchParams 每组参数，null 或空列表返回空数组
     * @return 每组参数对应的受影响行数
     * @throws UnsupportedOperationException 引擎不支持原生写入时抛出
     */
    @Override
    public int[] batchSql(String ql, List<Object[]> batchParams) {
        if (CollectionUtils.isEmpty(batchParams)) {
            return new int[0];
        }
        Object[] firstParams = batchParams.get(0) == null ? new Object[0] : batchParams.get(0);
        int[][] result = new int[1][];
        interceptUpdate(ql, firstParams, () -> {
            int[] r = getExecutor().batch(ql, batchParams);
            result[0] = r;
            return r.length > 0 ? r[r.length - 1] : 0;
        });
        return result[0];
    }

    /**
     * 获取指定数据源的方言。
     *
     * @param n 数据源名称
     * @return 方言实例，数据源不存在或非 SQL 数据源返回 空
     */
    @Override
    public Dialect getDialect(String n) {
        EngineDataSource<?> ds = getDataSource(n);
        return ds != null ? ds.getDialect() : null;
    }

    /**
     * 获取元数据操作入口，按默认数据源的协议自动加载对应的 meta数据 实现。
     *
     * <p>优先尝试通过 SPI 按 {@link Dialect#protocol()} 协议名查找注册的 MetaData 实现类，
     * 例如协议为 {@code "mysql"} 时加载 {@code MysqlMetaData}；
     * 未找到对应实现时回退到 {@link JdbcMetaData}。</p>
     *
     * @return 元数据操作接口
     */
    @Override
    public MetaData meta() {
        Dialect d = dialect();
        String protocol = d != null ? d.protocol() : null;
        if (protocol != null) {
            try {
                MetaData md = ServiceProvider.of(MetaData.class).getNewExtension(protocol, this);
                if (md instanceof JdbcMetaData jdbcMd) {
                    jdbcMd.setDataSource(getJdbcDataSource());
                }
                if (md != null) {
                    return md;
                }
            } catch (Exception e) {
                log.debug("协议 '{}' 的 MetaData SPI 解析失败，回退默认实现: {}", protocol, e.getMessage());
            }
        }
        return super.meta();
    }

    /**
     * 获取默认数据源的 JDBC 数据源，失败返回 空。
     * @return 获取jdbc数据源的结果
     */
    protected javax.sql.DataSource getJdbcDataSource() {
        try {
            com.chua.common.support.lang.datasource.engine.EngineDataSource<?> eds =
                    getDataSource(getDefaultDataSourceName());
            if (eds != null) {
                Object source = eds.getSource();
                if (source instanceof javax.sql.DataSource ds) {
                    return ds;
                }
            }
            // 回退：通过 Connection.unwrap 获取（连接用完即关，unwrap 出的 DataSource 独立存活）
            try (java.sql.Connection conn = getJdbcConnection()) {
                return conn.unwrap(javax.sql.DataSource.class);
            }
        } catch (Exception e) {
            log.warn("获取 JDBC DataSource 失败: {}", e.getMessage(), e);
            return null;
        }
    }

    // ==================== 更新 / 删除（真实 JDBC 执行） ====================

    /**
     * 基于 JDBC 执行更新操作，生成 更新 语句。
     *
     * <p>表名取实体类简单名的小写形式，与 {@link #executeNewQuery} 保持一致。</p>
     *
     * @param sql 更新 SQL 信息
     * @param <T> 实体类型
     * @return 受影响行数
     */
    @Override
    public <T> int executeUpdate(UpdateSql<T> sql) {
        // 与查询使用相同的表名（实体类简单名小写）
        String tableName = entityTableName(sql.entityClass());
        StringBuilder sqlBuilder = new StringBuilder("UPDATE ")
                .append(tableName)
                .append(" SET ")
                .append(sql.setClause());
        if (sql.hasWhere()) {
            sqlBuilder.append(" WHERE ").append(sql.whereClause());
        }
        String updateSql = sqlBuilder.toString();
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        return interceptUpdate(sql.whereClause(), params, () -> {
            try (Connection conn = getJdbcConnection();
                 PreparedStatement ps = conn.prepareStatement(updateSql)) {
                bindParams(ps, sql.params());
                return ps.executeUpdate();
            } catch (Exception e) {
                throw new RuntimeException("执行更新失败: " + updateSql, e);
            }
        });
    }

    /**
     * 基于 JDBC 执行删除操作，生成 删除 语句。
     *
     * <p>表名取实体类简单名的小写形式，与 {@link #executeNewQuery} 保持一致。</p>
     *
     * @param sql 删除 SQL 信息
     * @param <T> 实体类型
     * @return 受影响行数
     */
    @Override
    public <T> int executeDelete(DeleteSql<T> sql) {
        // 与查询使用相同的表名（实体类简单名小写）
        String tableName = entityTableName(sql.entityClass());
        StringBuilder sqlBuilder = new StringBuilder("DELETE FROM ").append(tableName);
        if (sql.hasWhere()) {
            sqlBuilder.append(" WHERE ").append(sql.whereClause());
        }
        String deleteSql = sqlBuilder.toString();
        Object[] params = sql.params() == null ? new Object[0] : sql.params().toArray(new Object[0]);
        return interceptUpdate(sql.whereClause(), params, () -> {
            try (Connection conn = getJdbcConnection();
                 PreparedStatement ps = conn.prepareStatement(deleteSql)) {
                bindParams(ps, sql.params());
                return ps.executeUpdate();
            } catch (Exception e) {
                throw new RuntimeException("执行删除失败: " + deleteSql, e);
            }
        });
    }

    /**
     * 将实体类解析为表名，优先读取 {@link com.chua.datasource.support.annotation.TableName}
     * 注解，未标注时驼峰转下划线，与 {@link #executeNewQuery} 的表名策略一致。
     *
     * @param entityClass 实体类
     * @param <T>         实体类型
     * @return 表名
     */
    private static <T> String entityTableName(Class<T> entityClass) {
        return resolveTableName(entityClass);
    }

    /**
     * 绑定参数到预编译语句，索引从 1 开始。
     *
     * @param ps     预编译语句
     * @param params 参数列表
     * @throws SQLException 绑定失败
     */
    private static void bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
        if (params == null) {
            return;
        }
        for (int i = 0; i < params.size(); i++) {
            ps.setObject(i + 1, params.get(i));
        }
    }

    // ==================== 触发器 / 存储过程获取（方言 SQL + JDBC 执行） ====================

    /**
     * 获取当前方言提供的默认数据源方言实例。
     *
     * @return 方言实例，数据源未配置或不可用时返回 空
     */
    private Dialect dialect() {
        String name = getDefaultDataSourceName();
        if (name == null) {
            return null;
        }
        EngineDataSource<?> ds = getDataSource(name);
        return ds != null ? ds.getDialect() : null;
    }

    /**
     * 获取默认数据源对应的 JDBC 连接。
     *
     * @return JDBC 连接
     * @throws Exception 数据源缺失或类型不支持时抛出
     */
    protected Connection getJdbcConnection() throws Exception {
        return getJdbcConnection(getDefaultDataSourceName());
    }

    /**
     * 获取指定数据源对应的 JDBC 连接。
     *
     * <p>命名数据源的执行器必须走本重载：只按默认数据源取连接会让
     * {@link #getExecutor(String)} 返回的执行器查询/写入到错误的库。</p>
     *
     * @param name 数据源名称
     * @return JDBC 连接
     * @throws Exception 数据源缺失或类型不支持时抛出
     */
    protected Connection getJdbcConnection(String name) throws Exception {
        EngineDataSource<?> ds = getDataSource(name);
        if (ds == null) {
            throw new IllegalStateException("数据源未配置: " + name);
        }
        Object source = ds.getSource();
        if (source instanceof DataSource dataSource) {
            return dataSource.getConnection();
        }
        throw new IllegalStateException("数据源类型不支持 JDBC 连接获取: "
                + (source != null ? source.getClass().getName() : "null"));
    }

    /**
     * 从结果集中按优先级读取字符串列，某些列不存在时降级读取下一个别名。
     *
     * @param rs     结果集
     * @param labels 候选列名（按优先级排列）
     * @return 列值，均不存在返回 空
     */
    private static String getString(ResultSet rs, String... labels) {
        for (String label : labels) {
            if (label == null) {
                continue;
            }
            try {
                return rs.getString(label);
            } catch (SQLException ignore) {
                // 该列名不存在，尝试下一个
            }
        }
        return null;
    }

    /**
     * 获取默认数据源下的所有触发器定义。
     *
     * @param schema 模式 名称，空 表示不限定
     * @return 触发器定义列表
     */
    public List<TriggerDefinition> getTriggers(String schema) {
        Dialect dialect = dialect();
        String sql = dialect != null ? dialect.getTriggerListSql(schema) : null;
        if (StringUtils.isEmpty(sql)) {
            throw new UnsupportedOperationException("当前数据库不支持获取触发器: "
                    + (dialect != null ? dialect.protocol() : "unknown"));
        }
        List<TriggerDefinition> result = Wraps.list();
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                result.add(parseTrigger(rs));
            }
        } catch (Exception e) {
            throw new RuntimeException("获取触发器列表失败: " + e.getMessage(), e);
        }
        return result;
    }

    /**
     * 获取指定触发器的定义。
     *
     * @param triggerName 触发器名
     * @param schema      模式 名称，空 表示不限定
     * @return 触发器定义，未找到返回 空
     */
    public TriggerDefinition getTrigger(String triggerName, String schema) {
        Dialect dialect = dialect();
        String sql = dialect != null ? dialect.getTriggerSql(triggerName, schema) : null;
        if (StringUtils.isEmpty(sql)) {
            throw new UnsupportedOperationException("当前数据库不支持获取触发器: "
                    + (dialect != null ? dialect.protocol() : "unknown"));
        }
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            if (rs.next()) {
                return parseTrigger(rs);
            }
        } catch (Exception e) {
            throw new RuntimeException("获取触发器定义失败: " + triggerName, e);
        }
        return null;
    }

    /**
     * 获取默认数据源下的所有存储过程定义。
     *
     * @param schema 模式 名称，空 表示不限定
     * @return 存储过程定义列表
     */
    public List<ProcedureDefinition> getProcedures(String schema) {
        Dialect dialect = dialect();
        String sql = dialect != null ? dialect.getProcedureListSql(schema) : null;
        if (StringUtils.isEmpty(sql)) {
            throw new UnsupportedOperationException("当前数据库不支持获取存储过程: "
                    + (dialect != null ? dialect.protocol() : "unknown"));
        }
        List<ProcedureDefinition> result = Wraps.list();
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                result.add(parseProcedure(rs));
            }
        } catch (Exception e) {
            throw new RuntimeException("获取存储过程列表失败: " + e.getMessage(), e);
        }
        return result;
    }

    /**
     * 获取指定存储过程的定义。
     *
     * @param procedureName 存储过程名
     * @param schema        模式 名称，空 表示不限定
     * @return 存储过程定义，未找到返回 空
     */
    public ProcedureDefinition getProcedure(String procedureName, String schema) {
        Dialect dialect = dialect();
        String sql = dialect != null ? dialect.getProcedureSql(procedureName, schema) : null;
        if (StringUtils.isEmpty(sql)) {
            throw new UnsupportedOperationException("当前数据库不支持获取存储过程: "
                    + (dialect != null ? dialect.protocol() : "unknown"));
        }
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            if (rs.next()) {
                return parseProcedure(rs);
            }
        } catch (Exception e) {
            throw new RuntimeException("获取存储过程定义失败: " + procedureName, e);
        }
        return null;
    }

    /**
     * 将触发器查询结果行映射为 {@link TriggerDefinition}。
     *
     * @param rs 结果集（已定位到当前行）
     * @return 触发器定义
     * @throws SQLException 读取出错
     */
    private static TriggerDefinition parseTrigger(ResultSet rs) throws SQLException {
        TriggerDefinition def = new TriggerDefinition();
        def.setName(getString(rs, "TRIGGER_NAME"));
        def.setSchema(getString(rs, "TRIGGER_SCHEMA", "TRIGGER_SCHEM"));
        def.setCatalog(getString(rs, "TRIGGER_CAT", "TRIGGER_CATALOG"));
        def.setTableName(getString(rs, "TABLE_NAME", "EVENT_OBJECT_TABLE"));
        def.setTiming(getString(rs, "ACTION_TIMING"));
        def.setEvent(getString(rs, "EVENT_MANIPULATION"));
        def.setBody(getString(rs, "ACTION_STATEMENT"));
        def.setStatus(getString(rs, "STATUS"));
        String orientation = getString(rs, "ACTION_ORIENTATION");
        def.setForEachRow(orientation == null || "ROW".equalsIgnoreCase(orientation));
        // 关联表缺失时从内容提取
        def.fillTableNameFromBody();
        return def;
    }

    /**
     * 将存储过程查询结果行映射为 {@link ProcedureDefinition}。
     *
     * @param rs 结果集（已定位到当前行）
     * @return 存储过程定义
     * @throws SQLException 读取出错
     */
    private static ProcedureDefinition parseProcedure(ResultSet rs) throws SQLException {
        ProcedureDefinition def = new ProcedureDefinition();
        def.setName(getString(rs, "ROUTINE_NAME", "PROCEDURE_NAME"));
        def.setSchema(getString(rs, "ROUTINE_SCHEMA", "PROCEDURE_SCHEM"));
        def.setCatalog(getString(rs, "ROUTINE_CATALOG", "PROCEDURE_CAT"));
        String returnType = getString(rs, "DATA_TYPE", "RETURN_TYPE");
        if (StringUtils.isNotEmpty(returnType) && !"null".equalsIgnoreCase(returnType)) {
            def.setReturnType(returnType);
        }
        def.setBody(getString(rs, "ROUTINE_DEFINITION", "BODY"));
        def.setComment(getString(rs, "ROUTINE_COMMENT", "REMARKS"));
        def.setSecurityType(getString(rs, "SECURITY_TYPE"));
        String language = getString(rs, "ROUTINE_BODY", "LANGUAGE");
        if (language != null && !"null".equalsIgnoreCase(language)) {
            def.setLanguage(language);
        }
        def.setStatus(getString(rs, "STATUS"));
        return def;
    }

    // ==================== SPI 能力入口 ====================

    /**
     * 获取用户管理器入口，通过 SPI 按当前方言协议加载实现。
     *
     * @return 用户管理器实例，无可用实现时返回 null
     * @deprecated 新代码请用 {@link #user()}（{@code MetaUser}）或
     *         {@link #metadata()} 统一门户
     */
    @Deprecated
    @Override
    public UserManager userManager() {
        return resolveManager(UserManager.class);
    }

    /**
     * 获取索引管理器入口，通过 SPI 按当前方言协议加载实现。
     *
     * @return 索引管理器实例，无可用实现时返回 null
     * @deprecated 新代码请用 {@link #index()}（{@code MetaIndex}）或
     *         {@link #metadata()} 统一门户
     */
    @Deprecated
    public IndexManager indexManager() {
        return resolveManager(IndexManager.class);
    }

    /**
     * 获取权限管理器入口，通过 SPI 按当前方言协议加载实现。
     *
     * @return 权限管理器实例，无可用实现时返回 null
     * @deprecated 新代码请用 {@link #permission()}（{@code MetaPermission}）或
     *         {@link #metadata()} 统一门户
     */
    @Deprecated
    public PermissionManager permissionManager() {
        return resolveManager(PermissionManager.class);
    }

    /**
     * 按指定数据源解析用户管理器（方言取自该数据源）。
     *
     * <p>多数据源下不同数据源可能属于不同数据库产品，按名解析才能拿到正确实现；
     * 与 {@link #getExecutor(String)} 同口径。</p>
     *
     * @param dataSourceName 数据源名称，{@code null} 表示默认数据源
     * @return 用户管理器实例，无可用实现时返回 null
     * @deprecated 新代码请用 {@link #user(String)}（{@code MetaUser}）
     */
    @Deprecated
    public UserManager userManager(String dataSourceName) {
        return resolveManager(UserManager.class, dataSourceName);
    }

    /**
     * 按指定数据源解析索引管理器（方言取自该数据源）。
     *
     * @param dataSourceName 数据源名称，{@code null} 表示默认数据源
     * @return 索引管理器实例，无可用实现时返回 null
     * @deprecated 新代码请用 {@code metadata()} 或 {@link #index()}
     */
    @Deprecated
    public IndexManager indexManager(String dataSourceName) {
        return resolveManager(IndexManager.class, dataSourceName);
    }

    /**
     * 按指定数据源解析权限管理器（方言取自该数据源）。
     *
     * @param dataSourceName 数据源名称，{@code null} 表示默认数据源
     * @return 权限管理器实例，无可用实现时返回 null
     * @deprecated 新代码请用 {@code metadata()} 或 {@link #permission()}
     */
    @Deprecated
    public PermissionManager permissionManager(String dataSourceName) {
        return resolveManager(PermissionManager.class, dataSourceName);
    }

    /**
     * 用户管理能力位：默认数据源的方言能解析到 {@code UserManager} 实现时为真。
     *
     * <p>与 {@code Engine#supportsUser()} 的区别：契约级能力位回答
     * 「{@code metadata().user()} 是否可用」，本方法回答
     * 「按方言的 {@code UserManager} SPI 是否可用」——后者是存量 SPI 通道，
     * 供尚未迁移的门户页探测。</p>
     *
     * @return true 表示 {@link #userManager()} 可返回非 null 实现
     */
    @Override
    public boolean supportsUser() {
        return super.supportsUser() || hasDialectManager(UserManager.class);
    }

    /**
     * 索引管理能力位：默认数据源的方言能解析到 {@code IndexManager} 实现时为真。
     *
     * @return true 表示 {@link #indexManager()} 可返回非 null 实现
     */
    @Override
    public boolean supportsIndex() {
        return super.supportsIndex() || hasDialectManager(IndexManager.class);
    }

    /**
     * 触发器能力位：以 {@code metadata().trigger()} 是否可用为准。
     *
     * <p>触发器没有独立的方言 SPI（走 {@code MetaData#trigger()}），
     * 因此不叠加方言探测。</p>
     *
     * @return true 表示 {@code metadata().trigger()} 可用
     */
    @Override
    public boolean supportsTrigger() {
        return super.supportsTrigger();
    }

    /**
     * 判断某个管理器 SPI 在当前方言下是否有实现（只探测存在性，不注入数据源）。
     *
     * @param clazz SPI 接口类型
     * @return true 表示该接口在当前方言名下登记了实现
     */
    private boolean hasDialectManager(Class<?> clazz) {
        try {
            String type = currentDialectProtocol();
            if (type == null || "unknown".equals(type)) {
                return false;
            }
            Object ext = ServiceProvider.of(clazz).getExtension(type);
            return ext != null;
        } catch (Exception e) {
            log.debug("探测 SPI 管理器 {} 失败: {}", clazz.getSimpleName(), e.getMessage());
            return false;
        }
    }

    /**
     * 获取当前方言协议名，用于 SPI 能力实现的按协议查找。
     *
     * @return 方言协议名（如 "mysql"），方言缺失时返回 "unknown"
     */
    private String currentDialectProtocol() {
        Dialect d = dialect();
        if (d != null) {
            return d.protocol();
        }
        return "unknown";
    }

    /**
     * 解析 Manager。
     *
     * @param clazz 类，不允许为 null
     * @return T 对象
     */
    @SuppressWarnings("unchecked")
    private <T> T resolveManager(Class<T> clazz) {
        return resolveManager(clazz, null);
    }

    /**
     * 按指定数据源解析 Manager（方言与数据源均取自该数据源）。
     *
     * @param clazz          SPI 接口类型
     * @param dataSourceName 数据源名称，{@code null} 表示默认数据源
     * @param <T>            SPI 类型
     * @return 实现实例，无可用实现或解析失败时返回 null
     */
    @SuppressWarnings("unchecked")
    private <T> T resolveManager(Class<T> clazz, String dataSourceName) {
        try {
            EngineDataSource<?> ds = getDataSource(dataSourceName != null ? dataSourceName : getDefaultDataSourceName());
            if (ds == null) {
                return null;
            }
            Dialect dialect = ds.getDialect();
            String type = dialect != null ? dialect.protocol() : null;
            if (type == null || type.isBlank()) {
                return null;
            }
            ServiceProvider<T> provider = ServiceProvider.of(clazz);
            T ext = provider.getExtension(type);
            if (ext == null) {
                return null;
            }
            if (ext instanceof DataSourceAware aware) {
                Object source = ds.getSource();
                if (source instanceof javax.sql.DataSource jdbc) {
                    aware.setDataSource(jdbc);
                }
            }
            return ext;
        } catch (Exception e) {
            log.debug("SPI 管理器 {} 解析失败: {}", clazz.getSimpleName(), e.getMessage());
            return null;
        }
    }

    // ==================== 数据库管理 ====================

    /**
     * 创建数据库（如果不存在）。
     * <p>建库语句优先通过 SPI 查找支持当前方言协议的
     * {@code DdlProvider} 扩展生成（如 MySQL 的 utf8mb4 语法）；
     * 无匹配扩展时使用内置语法兜底。</p>
     *
     * @param dbName 数据库名称
     * @return true 创建成功或已存在
     */
    public boolean createDatabase(String dbName) {
        if (StringUtils.isBlank(dbName)) {
            throw new IllegalArgumentException("数据库名不能为空");
        }
        String sql = resolveCreateDatabaseSql(dbName);
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
            return true;
        } catch (Exception e) {
            throw new RuntimeException("创建数据库失败: " + dbName, e);
        }
    }

    /**
     * 生成建库语句。
     * <p>遍历 {@code ddl-provider} SPI 扩展，取首个支持当前方言协议的实现生成语句；
     * 无匹配扩展时使用内置 MySQL 语法兜底。</p>
     *
     * @param dbName 数据库名称
     * @return 完整建库 DDL 语句
     */
    private String resolveCreateDatabaseSql(String dbName) {
        String protocol = currentDialectProtocol();
        DdlProvider provider = resolveDdlProvider(protocol);
        if (provider != null) {
            return provider.createDatabase(dbName);
        }
        String ident = escapeIdentifier(dbName);
        if ("mysql".equals(protocol) || "mariadb".equals(protocol)) {
            return "CREATE DATABASE IF NOT EXISTS " + ident
                    + " DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci";
        }
        return "CREATE DATABASE IF NOT EXISTS " + ident;
    }

    /**
     * 解析支持当前方言协议的 DDL 生成器扩展。
     *
     * <p>遍历 {@code ddl-provider} SPI 扩展，取首个 {@code supports} 当前协议的实现。
     * 兜底注册的 {@code DefaultDdlProvider#supports} 恒为 false，因此不会占用该位置。</p>
     *
     * @param protocol 方言协议名
     * @return 命中的扩展；无匹配时返回 null，由调用方走内置语法兜底
     */
    private DdlProvider resolveDdlProvider(String protocol) {
        for (DdlProvider provider : ServiceProvider.of(DdlProvider.class)
                .getNewExtensions(DdlProvider.SPI_NAME, this)) {
            if (provider.supports(protocol)) {
                return provider;
            }
        }
        return null;
    }

    /**
     * 删除数据库。
     * <p>与 {@link #createDatabase(String)} 对称：优先走 {@code ddl-provider} SPI 扩展，
     * 无匹配时使用内置 {@code DROP DATABASE IF EXISTS} 兜底。</p>
     *
     * @param dbName 数据库名称
     * @return true 删除成功
     * @throws IllegalArgumentException 数据库名为空时抛出
     */
    public boolean dropDatabase(String dbName) {
        if (StringUtils.isBlank(dbName)) {
            throw new IllegalArgumentException("数据库名不能为空");
        }
        String protocol = currentDialectProtocol();
        DdlProvider provider = resolveDdlProvider(protocol);
        String sql = provider != null
                ? provider.dropDatabase(dbName)
                : "DROP DATABASE IF EXISTS " + escapeIdentifier(dbName);
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
            return true;
        } catch (Exception e) {
            throw new RuntimeException("删除数据库失败: " + dbName, e);
        }
    }

    /**
     * 创建表。
     * <p>列名经 {@link com.chua.common.support.lang.datasource.dialect.SqlName} 白名单校验，
     * 类型名与约束由 {@code ddl-provider} SPI 扩展按方言生成；
     * 无匹配扩展时使用内置标准 SQL 兜底。</p>
     *
     * @param tableName 表名
     * @param columns   列定义列表
     * @return true 创建成功
     * @throws IllegalArgumentException 表名为空或列定义为空时抛出
     */
    public boolean createTable(String tableName,
                               List<ColumnDef> columns) {
        if (StringUtils.isBlank(tableName)) {
            throw new IllegalArgumentException("表名不能为空");
        }
        if (CollectionUtils.isEmpty(columns)) {
            throw new IllegalArgumentException("列定义不能为空");
        }
        String protocol = currentDialectProtocol();
        DdlProvider provider = resolveDdlProvider(protocol);
        String sql = provider != null
                ? provider.createTable(tableName, columns)
                : buildFallbackCreateTableSql(tableName, columns);
        try (Connection conn = getJdbcConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
            return true;
        } catch (Exception e) {
            throw new RuntimeException("创建表失败: " + tableName, e);
        }
    }

    /**
     * 生成 内置 建表 语句（无 SPI 扩展时的标准 SQL 兜底）。
     *
     * @param tableName 表名
     * @param columns   列定义列表
     * @return 完整建表 DDL 语句
     */
    private String buildFallbackCreateTableSql(String tableName,
                                               List<ColumnDef> columns) {
        String ident = escapeIdentifier(tableName);
        StringBuilder sb = new StringBuilder("CREATE TABLE IF NOT EXISTS ")
                .append(ident).append(" (\n");
        for (int i = 0; i < columns.size(); i++) {
            ColumnDef c = columns.get(i);
            if (c.getName() == null || c.getType() == null) {
                throw new IllegalArgumentException("列定义缺少 name 或 type: " + c);
            }
            sb.append("  ").append(SqlName.checkSimple(c.getName(), "列名"))
                    .append(' ').append(c.getType());
            if (c.isAutoIncrement()) {
                sb.append(" AUTO_INCREMENT");
            }
            if (!c.isNullable()) {
                sb.append(" NOT NULL");
            }
            // 默认值是 SQL 表达式而非绑定参数，无法用占位符，只能按标识符/字面量白名单放行
            if (c.getDefaultValue() != null && !c.getDefaultValue().isEmpty()) {
                sb.append(" DEFAULT ").append(escapeDefaultValue(c.getDefaultValue()));
            }
            if (c.isPrimaryKey()) {
                sb.append(" PRIMARY KEY");
            }
            if (i < columns.size() - 1) {
                sb.append(',');
            }
            sb.append('\n');
        }
        return sb.append(')').toString();
    }

    /**
     * 校验 默认值 表达式。
     *
     * <p>DDL 位置无法使用占位符，默认值只能拼进语句，因此按"调用方传入的已是
     * SQL 字面量文本"这一既有约定（见 {@code ColumnDef#defaultValue} 与
     * {@code Dialect#getColumnComment}）做白名单校验后<b>原样输出</b>，不再二次转义。</p>
     *
     * <p>放行三类：数字字面量、受限关键字（{@code NULL} / 时间函数 / 布尔）、
     * 以及引号配平的字符串字面量。第三类是关键——配平的引号意味着内容整体位于
     * 字符串内，即使内容含分号也不构成注入；引号不配平（如 {@code 'a'); DROP TABLE t; --}）
     * 会被拒绝。</p>
     *
     * @param raw 原始 默认值
     * @return 校验通过的 默认值（原样输出）
     * @throws IllegalArgumentException 默认值不在白名单内时抛出
     */
    private static String escapeDefaultValue(String raw) {
        String v = raw.trim();
        if (v.isEmpty()) {
            throw new IllegalArgumentException("默认值不能为空");
        }
        if (SAFE_DEFAULT_KEYWORDS.contains(v.toUpperCase(java.util.Locale.ROOT))) {
            return v;
        }
        if (NUMERIC_LITERAL.matcher(v).matches()) {
            return v;
        }
        if (STRING_LITERAL.matcher(v).matches()) {
            return v;
        }
        throw new IllegalArgumentException(
                "默认值必须是数字字面量、受限关键字（NULL/CURRENT_TIMESTAMP 等）或引号配平的字符串字面量: " + raw);
    }

    /**
     * 默认值允许的受限关键字（全大写比较）。
     */
    private static final java.util.Set<String> SAFE_DEFAULT_KEYWORDS = java.util.Set.of(
            "NULL", "TRUE", "FALSE",
            "CURRENT_TIMESTAMP", "CURRENT_DATE", "CURRENT_TIME",
            "NOW()", "LOCALTIMESTAMP", "LOCALTIME");

    /**
     * 数字字面量：整数或小数，可带符号。
     */
    private static final java.util.regex.Pattern NUMERIC_LITERAL =
            java.util.regex.Pattern.compile("[+-]?\\d+(\\.\\d+)?");

    /**
     * 字符串字面量：整体被一对单引号包裹，内部引号只能以 {@code ''} 成对出现。
     */
    private static final java.util.regex.Pattern STRING_LITERAL =
            java.util.regex.Pattern.compile("'([^']|'')*'");

    /**
     * 检查数据库是否存在。
     *
     * @param dbName 数据库名称
     * @return true 存在
     */
    public boolean databaseExists(String dbName) {
        if (StringUtils.isBlank(dbName)) {
            return false;
        }
        String protocol = currentDialectProtocol();
        try (Connection conn = getJdbcConnection()) {
            if ("mysql".equals(protocol) || "mariadb".equals(protocol)) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT SCHEMA_NAME FROM INFORMATION_SCHEMA.SCHEMATA WHERE SCHEMA_NAME = ?")) {
                    ps.setString(1, dbName);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next();
                    }
                }
            }
            try (ResultSet rs = conn.getMetaData().getCatalogs()) {
                while (rs.next()) {
                    if (dbName.equalsIgnoreCase(rs.getString(1))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            throw new RuntimeException("检查数据库存在性失败: " + dbName, e);
        }
    }

    /**
     * 列出所有数据库。
     *
     * @return 数据库名列表
     */
    public List<String> listDatabases() {
        List<String> result = Wraps.list();
        String protocol = currentDialectProtocol();
        boolean mysqlFamily = "mysql".equals(protocol) || "mariadb".equals(protocol);
        try (Connection conn = getJdbcConnection()) {
            if (mysqlFamily) {
                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery("SHOW DATABASES")) {
                    while (rs.next()) {
                        result.add(rs.getString(1));
                    }
                }
                return result;
            }
            try (ResultSet rs = conn.getMetaData().getCatalogs()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
            return result;
        } catch (Exception e) {
            throw new RuntimeException("列出数据库失败", e);
        }
    }

    /**
     * escapeIdentifier。
     *
     * @param name 名称，不允许为 null
     * @return 结果字符串
     */
    private static String escapeIdentifier(String name) {
        // 白名单校验：仅允许字母数字下划线（可带一层限定），杜绝拼接注入
        if (!SqlName.isSafe(name)) {
            throw new IllegalArgumentException("非法 SQL 标识符: " + name);
        }
        return name;
    }

    /**
     * escape字符串。
     * @param s s
     * @return escape字符串的结果
     */
    private static String escapeString(String s) {
        if (StringUtils.isEmpty(s)) {
            return "";
        }
        return StringUtils.replace(s, "'", "''");
    }
}

