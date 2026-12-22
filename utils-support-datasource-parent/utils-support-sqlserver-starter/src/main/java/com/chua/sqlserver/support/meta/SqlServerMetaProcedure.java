package com.chua.sqlserver.support.meta;

import com.chua.common.support.collection.wrap.Wraps;
import com.chua.common.support.lang.datasource.engine.Engine;
import com.chua.common.support.lang.datasource.engine.EngineDataSource;
import com.chua.common.support.lang.datasource.meta.ProcedureCreateBuilder;
import com.chua.common.support.lang.datasource.meta.model.ProcedureDef;
import com.chua.common.support.lang.datasource.meta.model.ProcedureParamDef;
import com.chua.datasource.support.meta.AbstractMetaData;
import com.chua.datasource.support.meta.AbstractMetaProcedure;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * SQL Server 存储过程元数据操作。
 *
 * <p>
 * 读路径只读取 SQL Server 的系统目录：{@code sys.procedures} 与 {@code sys.schemas}
 * 共同确定过程名称和所属模式，{@code sys.parameters} 读取参数，{@code sys.types}
 * 读取参数类型。{@code parameter_id = 0} 的返回值占位行在 SQL 中被排除，并在内存归并时
 * 再做一次防御性过滤。
 * </p>
 *
 * <p>
 * SQL Server 的完整过程定义保存在 {@code sys.sql_modules.definition}。该列受
 * {@code VIEW DEFINITION} 权限及对象元数据可见性控制：当前账号没有相应权限，或者系统目录
 * 没有返回该行时，读取结果中的 {@link ProcedureDef#getBody()} 保持 {@code null}。
 * 本实现不会根据过程名、参数或其它目录信息拼造过程体。
 * </p>
 *
 * <p>
 * 写路径先把模式名和过程名拆成两个标识符，分别进行非空、长度、控制字符和限定层级校验，
 * 再用 SQL Server 的方括号引用。标识符内部的右方括号按 SQL Server 规则加倍，例如
 * {@code p]; DROP TABLE t;--} 会整体变成 {@code [p]]; DROP TABLE t;--]}，不会闭合标识符
 * 并形成第二条语句。过程体按调用方传入的 T-SQL 原样执行，不包装成
 * {@code BEGIN ... END}，也不作为参数绑定。由于 JDBC 不识别 sqlcmd 的 {@code GO}
 * 批处理分隔符，过程体里只要出现独占一行的 {@code GO}（包括 {@code GO 5} 和行尾注释，
 * 不区分大小写）就会被明确拒绝。
 * </p>
 *
 * <p>
 * 能力边界：
 * <ul>
 *   <li>{@link ProcedureDef} 没有“过程/函数”字段；本类只读取 {@code sys.procedures}，
 *       不会把标量函数或表值函数混入结果。</li>
 *   <li>SQL Server 的 {@code OUTPUT} 参数在 T-SQL 中可同时提供输入值，因此读取时映射为
 *       {@code INOUT}，而不是只进不出的 {@code OUT}。</li>
 *   <li>{@code list()} 与未限定模式的 {@code get()} 使用当前用户的默认模式
 *       {@code SCHEMA_NAME()}；显式写成 {@code schema.name} 时使用指定模式。</li>
 *   <li>{@code orReplace()} 使用 SQL Server 2016 SP1 起支持的
 *       {@code CREATE OR ALTER PROCEDURE}，避免先删除再创建导致权限丢失。</li>
 *   <li>{@code comment()} 通过 {@code MS_Description} 扩展属性保存或更新，文本始终参数化。</li>
 *   <li>{@link ProcedureDef#getStatus()} 在 SQL Server 系统目录中没有等价枚举，保持
 *       {@code null}，不伪造 {@code VALID}</li>
 * </ul>
 * </p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class SqlServerMetaProcedure extends AbstractMetaProcedure {

    /**
     * SQL Server 标识符单个片段的保守长度上限，对应 {@code sysname} 的 128 个字符。
     */
    private static final int MAX_IDENTIFIER_LENGTH = 128;

    /**
     * {@code sys.parameters.parameter_id = 0} 表示存储过程的返回值占位，不对应真实参数。
     */
    private static final int RETURN_VALUE_PARAMETER_ID = 0;

    /**
     * 解析当前默认模式的查询；参数为显式模式，参数为空时回落到 {@code SCHEMA_NAME()}。
     */
    private static final String SCHEMA_SQL =
            "SELECT COALESCE(?, SCHEMA_NAME()) AS schema_name";

    /**
     * 存储过程主档查询。
     *
     * <p>使用 {@code LEFT JOIN sys.sql_modules} 保留“过程存在但定义不可见”的行，
     * 而不是把无 {@code VIEW DEFINITION} 权限误判成过程不存在。</p>
     */
    private static final String ROUTINE_SQL =
            "SELECT DB_NAME() AS procedure_catalog, s.name AS procedure_schema,"
                    + " p.name AS procedure_name, m.definition AS procedure_body"
                    + " FROM sys.procedures p"
                    + " INNER JOIN sys.schemas s ON s.schema_id = p.schema_id"
                    + " LEFT JOIN sys.sql_modules m ON m.object_id = p.object_id"
                    + " WHERE s.name = COALESCE(?, SCHEMA_NAME())";

    /**
     * 参数查询；{@code parameter_id <> 0} 排除存储过程返回值占位行。
     */
    private static final String PARAM_SQL =
            "SELECT DB_NAME() AS procedure_catalog, s.name AS procedure_schema,"
                    + " p.name AS procedure_name, prm.parameter_id AS parameter_id,"
                    + " prm.name AS parameter_name, typ.name AS type_name,"
                    + " typ.is_user_defined AS is_user_defined, ts.name AS type_schema,"
                    + " prm.max_length AS type_max_length, prm.precision AS type_precision,"
                    + " prm.scale AS type_scale, prm.is_output AS is_output"
                    + " FROM sys.procedures p"
                    + " INNER JOIN sys.schemas s ON s.schema_id = p.schema_id"
                    + " INNER JOIN sys.parameters prm ON prm.object_id = p.object_id"
                    + " INNER JOIN sys.types typ ON typ.user_type_id = prm.user_type_id"
                    + " LEFT JOIN sys.schemas ts ON ts.schema_id = typ.schema_id"
                    + " WHERE s.name = COALESCE(?, SCHEMA_NAME()) AND prm.parameter_id <> 0";

    /**
     * 新建或更新过程描述扩展属性；模式名、过程名和描述均以参数绑定。
     */
    private static final String COMMENT_SQL =
            "IF EXISTS (SELECT 1 FROM sys.extended_properties ep"
                    + " INNER JOIN sys.procedures p ON p.object_id = ep.major_id"
                    + " INNER JOIN sys.schemas s ON s.schema_id = p.schema_id"
                    + " WHERE s.name = ? AND p.name = ? AND ep.name = N'MS_Description'"
                    + " AND ep.minor_id = 0)"
                    + " BEGIN"
                    + " EXEC sys.sp_updateextendedproperty @name = N'MS_Description', @value = ?,"
                    + " @level0type = N'SCHEMA', @level0name = ?,"
                    + " @level1type = N'PROCEDURE', @level1name = ?;"
                    + " END"
                    + " ELSE"
                    + " BEGIN"
                    + " EXEC sys.sp_addextendedproperty @name = N'MS_Description', @value = ?,"
                    + " @level0type = N'SCHEMA', @level0name = ?,"
                    + " @level1type = N'PROCEDURE', @level1name = ?;"
                    + " END";

    /**
     * sqlcmd 批处理分隔符。JDBC 不会执行 {@code GO}，独占一行的分隔符必须在发送前拒绝。
     */
    private static final Pattern BATCH_SEPARATOR = Pattern.compile(
            "(?i)^GO(?:\\s+\\d+)?(?:\\s*(?:--.*|/\\*.*\\*/))?$");

    /**
     * 参数类型的安全子集，只允许类型名、可选模式限定、长度/精度以及 {@code READONLY}。
     */
    private static final Pattern PARAMETER_TYPE = Pattern.compile(
            "(?i)^[A-Za-z_][A-Za-z0-9_]*"
                    + "(?:\\.[A-Za-z_][A-Za-z0-9_]*)?"
                    + "(?:\\s*\\(\\s*(?:MAX|\\d+)(?:\\s*,\\s*\\d+)?\\s*\\))?"
                    + "(?:\\s+READONLY)?$");

    /**
     * SQL Server 过程参数只接受常规标识符字符；带 {@code @} 的参数名不能使用定界符。
     */
    private static final Pattern PARAMETER_NAME = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_@$#]{0,127}");

    /**
     * 构造方法（无过程名上下文）。
     *
     * @param metaData SQL Server 元数据入口
     * @param engine   引擎实例
     */
    protected SqlServerMetaProcedure(AbstractMetaData metaData, Engine engine) {
        super(metaData, engine);
    }

    /**
     * 构造方法（带过程名上下文）。
     *
     * @param metaData      SQL Server 元数据入口
     * @param engine        引擎实例
     * @param procedureName 默认存储过程名
     */
    protected SqlServerMetaProcedure(AbstractMetaData metaData, Engine engine, String procedureName) {
        super(metaData, engine, procedureName);
    }

    /**
     * 列出当前默认模式下的全部存储过程及其参数。
     *
     * @return 存储过程定义列表；未命中时返回空列表
     * @throws IllegalStateException 系统目录查询失败或 JDBC 数据源不可用
     */
    @Override
    public List<ProcedureDef> list() {
        return readRoutines(null);
    }

    /**
     * 获取指定存储过程的定义。
     *
     * @param procedureName 过程名，可写成 {@code name} 或 {@code schema.name}；
     *                      为 {@code null} 时使用构造期上下文
     * @return 过程定义；不存在时返回 {@code null}
     * @throws IllegalArgumentException 过程名为空、非法或限定层级过多
     * @throws IllegalStateException    未指定过程名或系统目录查询失败
     */
    @Override
    public ProcedureDef get(String procedureName) {
        String target = procedureName == null ? this.procedureName : procedureName;
        if (target == null) {
            throw new IllegalStateException("未指定存储过程名");
        }
        List<ProcedureDef> definitions = readRoutines(target);
        return definitions.isEmpty() ? null : definitions.get(0);
    }

    /**
     * 创建存储过程链式构建器。
     *
     * @param procedureName 过程名，可写成 {@code name} 或 {@code schema.name}
     * @return SQL Server 专用建过程构建器
     * @throws IllegalArgumentException 过程名为空、非法或限定层级过多
     */
    @Override
    public ProcedureCreateBuilder create(String procedureName) {
        return new SqlServerProcedureCreateBuilder(this, parseObjectName(procedureName, "存储过程名"));
    }

    /**
     * 删除指定存储过程。
     *
     * <p>生成的语句严格为 {@code DROP PROCEDURE [schema].[name]}。模式未显式给出时先解析
     * 当前默认模式。过程不存在时由 SQL Server 返回错误，本方法不会静默吞掉失败。</p>
     *
     * @param procedureName 过程名，可写成 {@code name} 或 {@code schema.name}
     * @return 执行成功返回 {@code true}
     * @throws IllegalArgumentException 过程名为空、非法或限定层级过多
     * @throws IllegalStateException    当前模式解析失败或 DDL 执行失败
     */
    @Override
    public boolean drop(String procedureName) {
        ObjectName target = parseObjectName(procedureName, "存储过程名");
        String schema = resolveSchema(target.schema());
        String sql = "DROP PROCEDURE " + quoteReference(schema, target.name());
        return executeRaw(metaData, "删除存储过程 " + target.displayName(), sql);
    }

    /**
     * 调用构造期上下文指定的存储过程。
     *
     * @param args 输入参数值，允许包含 {@code null}
     * @return 首个结果集的全部行；过程不产生结果集时返回空列表
     * @throws IllegalStateException 未指定过程名、参数值无法绑定或调用失败
     */
    @Override
    public List<Map<String, Object>> call(Object... args) {
        return call(procedureName, args);
    }

    /**
     * 调用指定存储过程并收集首个结果集。
     *
     * <p>方法使用参数化 {@code EXEC} 语句，参数值不会被拼进 SQL。公共模型没有输出参数
     * 接收位，因此这里只负责输入值绑定和结果集读取，不尝试回填 {@code OUTPUT} 参数。</p>
     *
     * @param procedureName 过程名，可写成 {@code name} 或 {@code schema.name}
     * @param args          输入参数值，允许包含 {@code null}
     * @return 首个结果集的全部行；过程不产生结果集时返回空列表
     * @throws IllegalArgumentException 过程名为空、非法或限定层级过多
     * @throws IllegalStateException    当前模式解析失败或调用失败
     */
    @Override
    public List<Map<String, Object>> call(String procedureName, Object... args) {
        ObjectName target = parseObjectName(procedureName, "存储过程名");
        String schema = resolveSchema(target.schema());
        List<Object> values = argumentList(args);
        StringBuilder sql = new StringBuilder("EXEC ").append(quoteReference(schema, target.name()));
        if (!values.isEmpty()) {
            sql.append(' ');
            for (int i = 0; i < values.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                sql.append('?');
            }
        }
        return executeCall(metaData, "调用存储过程 " + target.displayName(), sql.toString(), values);
    }

    /**
     * 读取过程主档和参数并在内存归并。
     *
     * @param name 过程名过滤条件；{@code null} 表示当前默认模式下的全部过程
     * @return 过程定义列表
     * @throws IllegalStateException 系统目录查询失败
     */
    private List<ProcedureDef> readRoutines(String name) {
        ObjectName target = name == null ? null : parseObjectName(name, "存储过程名");
        String schema = target != null && target.schema() != null ? target.schema() : metaData.getSchema();
        String procedureName = target == null ? null : target.name();
        String suffix = target == null ? "" : " " + target.displayName();

        String routineSql = ROUTINE_SQL + (procedureName == null ? "" : " AND p.name = ?")
                + " ORDER BY s.name, p.name";
        List<Object> routineArgs = procedureName == null
                ? argumentList(schema) : argumentList(schema, procedureName);
        List<RoutineRow> routines = query(metaData, "查询存储过程" + suffix, routineSql, routineArgs,
                RoutineRow::read);
        if (routines.isEmpty()) {
            return new ArrayList<>();
        }

        String paramSql = PARAM_SQL + (procedureName == null ? "" : " AND p.name = ?")
                + " ORDER BY s.name, p.name, prm.parameter_id";
        List<Object> paramArgs = procedureName == null
                ? argumentList(schema) : argumentList(schema, procedureName);
        List<ParamRow> parameters = query(metaData, "查询存储过程参数" + suffix, paramSql, paramArgs,
                ParamRow::read);
        Map<RoutineKey, List<ProcedureParamDef>> groupedParameters = new LinkedHashMap<>();
        for (ParamRow row : parameters) {
            if (Objects.equals(row.parameterId(), RETURN_VALUE_PARAMETER_ID)) {
                continue;
            }
            ProcedureParamDef parameter = new ProcedureParamDef();
            parameter.setName(stripParameterPrefix(row.parameterName()));
            parameter.setType(formatParameterType(row));
            parameter.setDirection(row.output() ? "INOUT" : "IN");
            parameter.setPosition(row.parameterId());
            groupedParameters.computeIfAbsent(new RoutineKey(row.schema(), row.name()),
                    ignored -> new ArrayList<>()).add(parameter);
        }

        List<ProcedureDef> definitions = new ArrayList<>(routines.size());
        for (RoutineRow row : routines) {
            definitions.add(row.toDefinition(groupedParameters.getOrDefault(
                    new RoutineKey(row.schema(), row.name()), Collections.emptyList())));
        }
        return definitions;
    }

    /**
     * 解析显式模式；未给出模式时查询当前用户的默认模式。
     *
     * @param explicitSchema 已校验的显式模式，可为 {@code null}
     * @return 非空模式名
     * @throws IllegalStateException 当前默认模式无法读取
     */
    private String resolveSchema(String explicitSchema) {
        if (explicitSchema != null) {
            return explicitSchema;
        }
        String schema = queryOne(metaData, "解析 SQL Server 当前模式", SCHEMA_SQL,
                argumentList(metaData.getSchema()), resultSet -> trimToNull(resultSet.getString("schema_name")));
        if (schema == null) {
            throw new IllegalStateException("无法解析 SQL Server 当前默认模式");
        }
        return schema;
    }

    /**
     * 把 {@code sys.parameters.name} 的 {@code @} 前缀去掉，使读回名称与
     * {@code ProcedureCreateBuilder.in/out/inout} 的入参名称保持一致。
     *
     * @param name 系统目录中的参数名，可能带 {@code @} 前缀
     * @return 去掉单个前导 {@code @} 后的名称；输入为空时原样返回 {@code null}
     */
    private static String stripParameterPrefix(String name) {
        if (name == null || !name.startsWith("@")) {
            return name;
        }
        return name.replaceFirst("^@", "");
    }

    /**
     * 根据 {@code sys.types} 及参数长度/精度信息渲染参数类型。
     *
     * @param row 系统目录参数行
     * @return SQL Server 类型文本；目录缺失类型时返回 {@code null}
     */
    private static String formatParameterType(ParamRow row) {
        String typeName = trimToNull(row.typeName());
        if (typeName == null) {
            return null;
        }
        if (row.userDefined()) {
            String schema = row.typeSchema();
            return schema == null ? quoteIdentifier(typeName)
                    : quoteReference(schema, typeName);
        }

        String lower = typeName.toLowerCase(Locale.ROOT);
        Integer length = row.maxLength();
        Integer precision = row.precision();
        Integer scale = row.scale();
        if (Arrays.asList("varchar", "char", "varbinary", "binary").contains(lower) && length != null) {
            return typeName + "(" + (length == -1 ? "max" : length) + ")";
        }
        if (Arrays.asList("nvarchar", "nchar").contains(lower) && length != null) {
            String renderedLength = length == -1 ? "max" : String.valueOf(length / 2);
            return typeName + "(" + renderedLength + ")";
        }
        if (Arrays.asList("decimal", "numeric").contains(lower) && precision != null && scale != null) {
            return typeName + "(" + precision + "," + scale + ")";
        }
        if (Arrays.asList("datetime2", "datetimeoffset", "time").contains(lower) && scale != null) {
            return typeName + "(" + scale + ")";
        }
        if ("float".equals(lower) && precision != null) {
            return typeName + "(" + precision + ")";
        }
        return typeName;
    }

    /**
     * 解析并严格校验 {@code name} 或 {@code schema.name}。
     *
     * <p>每一段最多 128 个字符，不能为空，不能含控制字符，不能带首尾空白，也不能包含
     * 超过一层的点号限定。除这些结构性限制外，空格、分号和方括号等可打印字符都允许出现，
     * 最终统一由 {@link #quoteIdentifier(String)} 按 SQL Server 规则引用。</p>
     *
     * @param value 原始名称
     * @param label 错误信息中的用途描述
     * @return 已拆分的对象名
     * @throws IllegalArgumentException 名称为空、含控制字符、超长或限定层级过多
     */
    private static ObjectName parseObjectName(String value, String label) {
        if (value == null) {
            throw new IllegalArgumentException(label + "不能为 null");
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (!value.equals(value.trim())) {
            throw new IllegalArgumentException(label + "不能包含首尾空白: " + value);
        }
        int dot = value.indexOf('.');
        if (dot >= 0 && value.indexOf('.', dot + 1) >= 0) {
            throw new IllegalArgumentException(label + "最多只允许 schema.name 一层限定: " + value);
        }
        String schema = dot < 0 ? null : value.substring(0, dot);
        String name = dot < 0 ? value : value.substring(dot + 1);
        if (schema != null) {
            validateIdentifierPart(schema, label + "的模式部分");
        }
        validateIdentifierPart(name, label);
        return new ObjectName(schema, name);
    }

    /**
     * 校验一个不含限定符的标识符片段。
     *
     * @param value 待校验片段
     * @param label 错误信息中的用途描述
     * @throws IllegalArgumentException 片段为空、含控制字符、超长或带首尾空白
     */
    private static void validateIdentifierPart(String value, String label) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (!value.equals(value.trim())) {
            throw new IllegalArgumentException(label + "不能包含首尾空白: " + value);
        }
        if (value.codePointCount(0, value.length()) > MAX_IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException(label + "不能超过 " + MAX_IDENTIFIER_LENGTH + " 个字符");
        }
        value.codePoints().forEach(codePoint -> {
            if (codePoint < 0x20 || codePoint == 0x7f) {
                throw new IllegalArgumentException(label + "含非法控制字符");
            }
        });
    }

    /**
     * 按 SQL Server 规则引用单个标识符。
     *
     * @param identifier 已校验的标识符片段
     * @return 形如 {@code [name]} 的引用结果，内部 {@code ]} 已加倍
     */
    private static String quoteIdentifier(String identifier) {
        validateIdentifierPart(identifier, "SQL Server 标识符");
        return "[" + identifier.replace("]", "]]") + "]";
    }

    /**
     * 构造 {@code [schema].[name]} 形式的对象引用。
     *
     * @param schema        已校验的模式名
     * @param procedureName 已校验的过程名
     * @return 完全引用的过程引用名
     */
    private static String quoteReference(String schema, String procedureName) {
        return quoteIdentifier(schema) + "." + quoteIdentifier(procedureName);
    }

    /**
     * 判断过程体是否包含独占一行的 sqlcmd 批处理分隔符。
     *
     * <p>检测按行进行并忽略行首尾空白，支持 {@code GO 5} 与分隔符后的行注释。
     * 为安全起见，即使 {@code GO} 恰好位于多行字符串字面量的一行，也会被保守拒绝。</p>
     *
     * @param body 原始过程体
     * @return 存在批处理分隔符时返回 {@code true}
     */
    private static boolean containsBatchSeparator(String body) {
        for (String line : body.split("\\R", -1)) {
            if (BATCH_SEPARATOR.matcher(line.trim()).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 校验并返回存储过程参数的类型片段。
     *
     * @param type 参数类型，如 {@code INT}、{@code NVARCHAR(50)}、{@code dbo.Code} 或
     *             {@code dbo.CodeTable READONLY}
     * @return 原样返回通过校验的类型片段
     * @throws IllegalArgumentException 类型为空或含有会改变语句结构的字符
     */
    private static String checkParameterType(String type) {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("参数类型不能为空");
        }
        String normalized = type.trim();
        if (!PARAMETER_TYPE.matcher(normalized).matches()) {
            throw new IllegalArgumentException("参数类型含非法字符或结构: " + type);
        }
        return normalized;
    }

    /**
     * 校验参数名并去掉调用方可选的 {@code @} 前缀。
     *
     * <p>SQL Server 明确不支持以定界符表示变量名或过程参数名，所以参数名不能走
     * {@link #quoteIdentifier(String)} 的方括号路径，只能采用常规标识符字符集。</p>
     *
     * @param name 参数名
     * @return 使用 {@code @name} 形式的安全参数名
     * @throws IllegalArgumentException 参数名为空或不是合法常规标识符
     */
    private static String parameterName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("参数名不能为 null");
        }
        String raw = name.startsWith("@") ? name.substring(1) : name;
        if (!PARAMETER_NAME.matcher(raw).matches()) {
            throw new IllegalArgumentException("SQL Server 过程参数名必须是常规标识符: " + name);
        }
        return "@" + raw;
    }

    /**
     * 把可空的值参数规整为可变参数列表。
     *
     * @param args 原始值数组，可为 {@code null}
     * @return 有序参数列表，永不为 {@code null}
     */
    private static List<Object> argumentList(Object... args) {
        List<Object> result = new ArrayList<>();
        if (args != null) {
            result.addAll(Arrays.asList(args));
        }
        return result;
    }

    /**
     * 将空白字符串归一为 {@code null}。
     *
     * @param value 原始值
     * @return 去首尾空白后的值；空白输入返回 {@code null}
     */
    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 获取默认数据源。
     *
     * @param metaData 元数据入口
     * @return JDBC 数据源
     * @throws IllegalStateException 默认数据源不存在或底层对象不是 JDBC 数据源
     */
    private static DataSource dataSource(AbstractMetaData metaData) {
        Engine engine = metaData.getEngine();
        if (engine != null) {
            EngineDataSource<?> source = engine.getDataSource(engine.getDefaultDataSourceName());
            if (source != null && source.getSource() instanceof DataSource value) {
                return value;
            }
        }
        throw new IllegalStateException("默认数据源未配置或不是 JDBC 数据源，无法读取 SQL Server 元数据");
    }

    /**
     * 执行只读系统目录查询。
     *
     * @param metaData 元数据入口
     * @param context  业务上下文
     * @param sql      预编译 SQL
     * @param args     绑定参数，允许 {@code null}
     * @param mapper   行映射器
     * @param <T>      行类型
     * @return 查询结果，永不为 {@code null}
     * @throws IllegalStateException 查询失败
     */
    private static <T> List<T> query(AbstractMetaData metaData, String context, String sql, List<?> args,
                                     SqlRowMapper<T> mapper) {
        try (Connection connection = dataSource(metaData).getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<T> rows = new ArrayList<>();
                while (resultSet.next()) {
                    rows.add(mapper.map(resultSet));
                }
                return rows;
            }
        } catch (SQLException | IllegalStateException exception) {
            throw describe(exception, "SQL Server " + context, sql, args);
        }
    }

    /**
     * 执行只读系统目录查询并返回首行。
     *
     * @param metaData 元数据入口
     * @param context  业务上下文
     * @param sql      预编译 SQL
     * @param args     绑定参数
     * @param mapper   行映射器
     * @param <T>      行类型
     * @return 首行；无数据时返回 {@code null}
     * @throws IllegalStateException 查询失败
     */
    private static <T> T queryOne(AbstractMetaData metaData, String context, String sql, List<?> args,
                                  SqlRowMapper<T> mapper) {
        List<T> rows = query(metaData, context, sql, args, mapper);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 用普通 {@link Statement} 原样执行 DDL。
     *
     * <p>过程体允许包含问号字符，因此不能使用 {@link PreparedStatement}；否则数据库会把
     * 文本中的 {@code ?} 误认成绑定占位符。安全性由已引用的模式/过程名以及过程体不含
     * {@code GO} 的规则保证。</p>
     *
     * @param metaData 元数据入口
     * @param context  业务上下文
     * @param sql      完整 DDL
     * @return 执行成功返回 {@code true}
     * @throws IllegalStateException 执行失败
     */
    private static boolean executeRaw(AbstractMetaData metaData, String context, String sql) {
        try (Connection connection = dataSource(metaData).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
            return true;
        } catch (SQLException | IllegalStateException exception) {
            throw describe(exception, "SQL Server " + context, sql, Collections.emptyList());
        }
    }

    /**
     * 执行带绑定参数的扩展属性更新语句。
     *
     * @param metaData 元数据入口
     * @param context  业务上下文
     * @param sql      预编译 SQL
     * @param args     绑定参数
     * @throws IllegalStateException 执行失败
     */
    private static void executePrepared(AbstractMetaData metaData, String context, String sql, List<?> args) {
        try (Connection connection = dataSource(metaData).getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            statement.execute();
        } catch (SQLException | IllegalStateException exception) {
            throw describe(exception, "SQL Server " + context, sql, args);
        }
    }

    /**
     * 执行参数化存储过程调用并收集首个结果集。
     *
     * @param metaData 元数据入口
     * @param context  业务上下文
     * @param sql      参数化 {@code EXEC} 语句
     * @param args     输入参数
     * @return 首个结果集的行列表；无结果集时为空列表
     * @throws IllegalStateException 调用失败
     */
    private static List<Map<String, Object>> executeCall(AbstractMetaData metaData, String context,
                                                          String sql, List<?> args) {
        try (Connection connection = dataSource(metaData).getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, args);
            List<Map<String, Object>> rows = new ArrayList<>();
            if (statement.execute()) {
                try (ResultSet resultSet = statement.getResultSet()) {
                    while (resultSet.next()) {
                        rows.add(rowOf(resultSet));
                    }
                }
            }
            return rows;
        } catch (SQLException | IllegalStateException exception) {
            throw describe(exception, "SQL Server " + context, sql, args);
        }
    }

    /**
     * 绑定参数；{@code null} 统一按 {@code NVARCHAR} 下发，便于与 SQL Server 的
     * {@code SYSNAME}/{@code NVARCHAR} 表达式协同工作。
     *
     * @param statement 预编译语句
     * @param args      参数列表
     * @throws SQLException 绑定失败
     */
    private static void bind(PreparedStatement statement, List<?> args) throws SQLException {
        if (args == null || args.isEmpty()) {
            return;
        }
        for (int index = 0; index < args.size(); index++) {
            Object value = args.get(index);
            if (value == null) {
                statement.setNull(index + 1, Types.NVARCHAR);
            } else {
                statement.setObject(index + 1, value);
            }
        }
    }

    /**
     * 把结果集当前行读取为有序 Map。
     *
     * @param resultSet 已定位到当前行的结果集
     * @return 列标签到列值的有序映射
     * @throws SQLException 读取失败
     */
    private static Map<String, Object> rowOf(ResultSet resultSet) throws SQLException {
        ResultSetMetaData metadata = resultSet.getMetaData();
        Map<String, Object> row = Wraps.linkedMap();
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            String label = metadata.getColumnLabel(index);
            row.put(label == null || label.isEmpty() ? "COL_" + index : label, resultSet.getObject(index));
        }
        return row;
    }

    /**
     * 组装带上下文和原 SQL 的异常，确保底层错误不会被伪装成“无数据”。
     *
     * @param cause   原始异常
     * @param context 业务上下文
     * @param sql     SQL 文本
     * @param args    绑定参数
     * @return 运行时异常
     */
    private static IllegalStateException describe(Throwable cause, String context, String sql, List<?> args) {
        StringBuilder message = new StringBuilder(context).append("失败");
        if (args != null && !args.isEmpty()) {
            message.append("，参数=").append(args);
        }
        message.append("，SQL=").append(sql);
        return new IllegalStateException(message.toString(), cause);
    }

    /**
     * 系统目录结果集行映射器。
     *
     * @param <T> 映射后的行类型
     */
    @FunctionalInterface
    private interface SqlRowMapper<T> {

        /**
         * 映射结果集当前行。
         *
         * @param resultSet 已定位到当前行的结果集
         * @return 映射结果
         * @throws SQLException 读取列失败
         */
        T map(ResultSet resultSet) throws SQLException;
    }

    /**
     * 过程主档与参数结果的归并键。
     *
     * @param schema 过程所属模式
     * @param name   过程名
     */
    private record RoutineKey(String schema, String name) {
    }

    /**
     * 已解析的 SQL Server 对象名。
     *
     * @param schema 模式名；未显式给出时为 {@code null}
     * @param name   对象名
     */
    private record ObjectName(String schema, String name) {

        /**
         * 返回用于日志与错误信息的未引用名称。
         *
         * @return {@code name} 或 {@code schema.name}
         */
        String displayName() {
            return schema == null ? name : schema + "." + name;
        }
    }

    /**
     * {@code sys.procedures} 与 {@code sys.sql_modules} 联查后的单行值。
     *
     * @param catalog 当前数据库名
     * @param schema  过程所属模式
     * @param name    过程名
     * @param body    完整定义文本；权限不足或目录未返回时为 {@code null}
     */
    private record RoutineRow(String catalog, String schema, String name, String body) {

        /**
         * 读取结果集当前行。
         *
         * @param resultSet 结果集
         * @return 主档行
         * @throws SQLException 读取列失败
         */
        static RoutineRow read(ResultSet resultSet) throws SQLException {
            return new RoutineRow(trimToNull(resultSet.getString("procedure_catalog")),
                    resultSet.getString("procedure_schema"),
                    resultSet.getString("procedure_name"),
                    resultSet.getString("procedure_body"));
        }

        /**
         * 转换为公共过程定义。
         *
         * @param parameters 已归并的真实参数
         * @return 公共过程定义
         */
        ProcedureDef toDefinition(List<ProcedureParamDef> parameters) {
            ProcedureDef definition = new ProcedureDef();
            definition.setName(name);
            definition.setCatalog(catalog);
            definition.setSchema(schema);
            definition.setLanguage("T-SQL");
            definition.setBody(body);
            definition.setParams(List.copyOf(parameters));
            // sys.procedures 没有 VALID/INVALID 状态，returnType 与 securityType 也不在目录中。
            return definition;
        }
    }

    /**
     * {@code sys.parameters} 与 {@code sys.types} 联查后的单行值。
     *
     * @param catalog     当前数据库名
     * @param schema      过程所属模式
     * @param name        过程名
     * @param parameterId 参数序号；0 为返回值占位
     * @param parameterName 参数名，SQL Server 通常带 {@code @} 前缀
     * @param typeName    类型名
     * @param userDefined 是否为用户定义类型
     * @param typeSchema  类型所属模式
     * @param maxLength   类型最大长度元数据
     * @param precision   数值或时间类型的精度
     * @param scale       数值或时间类型的小数位
     * @param output      是否为 {@code OUTPUT} 参数
     */
    private record ParamRow(String catalog, String schema, String name, Integer parameterId,
                            String parameterName, String typeName, boolean userDefined, String typeSchema,
                            Integer maxLength, Integer precision, Integer scale, boolean output) {

        /**
         * 读取结果集当前行。
         *
         * @param resultSet 结果集
         * @return 参数行
         * @throws SQLException 读取列失败
         */
        static ParamRow read(ResultSet resultSet) throws SQLException {
            return new ParamRow(trimToNull(resultSet.getString("procedure_catalog")),
                    resultSet.getString("procedure_schema"),
                    resultSet.getString("procedure_name"),
                    nullableInteger(resultSet, "parameter_id"),
                    trimToNull(resultSet.getString("parameter_name")),
                    trimToNull(resultSet.getString("type_name")),
                    resultSet.getBoolean("is_user_defined"),
                    trimToNull(resultSet.getString("type_schema")),
                    nullableInteger(resultSet, "type_max_length"),
                    nullableInteger(resultSet, "type_precision"),
                    nullableInteger(resultSet, "type_scale"),
                    resultSet.getBoolean("is_output"));
        }

        /**
         * 读取可空整数列。
         *
         * @param resultSet 结果集
         * @param label     列标签
         * @return 列值；SQL {@code NULL} 对应 Java {@code null}
         * @throws SQLException 读取列失败
         */
        private static Integer nullableInteger(ResultSet resultSet, String label) throws SQLException {
            int value = resultSet.getInt(label);
            return resultSet.wasNull() ? null : value;
        }
    }

    /**
     * SQL Server 建存储过程链式构建器。
     */
    private static final class SqlServerProcedureCreateBuilder implements ProcedureCreateBuilder {

        /**
         * 所属过程元数据入口。
         */
        private final SqlServerMetaProcedure metaProcedure;

        /**
         * 已校验的目标对象名。
         */
        private final ObjectName target;

        /**
         * 参数声明列表。
         */
        private final List<String> parameters = Wraps.list();

        /**
         * 原始过程体片段。
         */
        private final StringBuilder body = new StringBuilder();

        /**
         * 过程语言，SQL Server 只支持 T-SQL。
         */
        private String language = "T-SQL";

        /**
         * {@code EXECUTE AS} 目标，可为 {@code null}。
         */
        private String executeAs;

        /**
         * 过程描述，可为 {@code null}。
         */
        private String comment;

        /**
         * 是否使用 {@code CREATE OR ALTER PROCEDURE}。
         */
        private boolean orReplace;

        /**
         * 构造 SQL Server 建过程构建器。
         *
         * @param metaProcedure 所属过程元数据入口
         * @param target        已校验的目标对象名
         */
        SqlServerProcedureCreateBuilder(SqlServerMetaProcedure metaProcedure, ObjectName target) {
            this.metaProcedure = metaProcedure;
            this.target = target;
        }

        /**
         * 添加输入参数。
         *
         * @param name 参数名；可带一个可选的 {@code @} 前缀
         * @param type SQL Server 参数类型
         * @return 当前构建器
         */
        @Override
        public ProcedureCreateBuilder in(String name, String type) {
            return parameter(name, type, "IN");
        }

        /**
         * 添加输出参数。
         *
         * @param name 参数名；可带一个可选的 {@code @} 前缀
         * @param type SQL Server 参数类型
         * @return 当前构建器
         */
        @Override
        public ProcedureCreateBuilder out(String name, String type) {
            return parameter(name, type, "OUT");
        }

        /**
         * 添加输入输出参数。
         *
         * @param name 参数名；可带一个可选的 {@code @} 前缀
         * @param type SQL Server 参数类型
         * @return 当前构建器
         */
        @Override
        public ProcedureCreateBuilder inout(String name, String type) {
            return parameter(name, type, "INOUT");
        }

        /**
         * 添加指定方向的参数。
         *
         * <p>SQL Server 没有显式 {@code IN} 关键字；{@code OUT} 与 {@code INOUT}
         * 都生成 {@code OUTPUT}。因此调用方不应依赖方向字段区分只输出和输入输出，
         * 读回时统一归一为 {@code INOUT}。</p>
         *
         * @param name      参数名
         * @param type      参数类型
         * @param direction 方向，只接受 {@code IN}/{@code OUT}/{@code INOUT}
         * @return 当前构建器
         * @throws IllegalArgumentException 参数名、类型或方向非法
         */
        @Override
        public ProcedureCreateBuilder param(String name, String type, String direction) {
            return parameter(name, type, direction);
        }

        /**
         * 追加原始过程体。
         *
         * @param sql 原始 T-SQL 片段，允许多次追加
         * @return 当前构建器
         * @throws IllegalArgumentException 片段为 {@code null}
         */
        @Override
        public ProcedureCreateBuilder body(String sql) {
            if (sql == null) {
                throw new IllegalArgumentException("存储过程体不能为 null");
            }
            body.append(sql);
            return this;
        }

        /**
         * 设置过程语言。
         *
         * @param value 语言名，接受 {@code T-SQL}/{@code TSQL}/{@code SQL} 或空白；
         *              空白表示沿用 T-SQL
         * @return 当前构建器
         * @throws UnsupportedOperationException 指定了 SQL Server 不支持的嵌入式过程语言
         */
        @Override
        public ProcedureCreateBuilder language(String value) {
            if (value == null || value.isBlank()) {
                language = "T-SQL";
                return this;
            }
            String normalized = value.trim().toUpperCase(Locale.ROOT);
            if (!"T-SQL".equals(normalized) && !"TSQL".equals(normalized) && !"SQL".equals(normalized)) {
                throw new UnsupportedOperationException(
                        "SQL Server 过程构建器只支持 T-SQL；CLR 过程需使用 EXTERNAL NAME，不在本接口能力内: " + value);
            }
            language = "T-SQL";
            return this;
        }

        /**
         * 设置执行身份。
         *
         * <p>公共接口的 {@code DEFINER}/{@code INVOKER} 分别映射为 SQL Server 的
         * {@code OWNER}/{@code CALLER}。</p>
         *
         * @param securityType {@code DEFINER}、{@code INVOKER} 或 {@code null}
         * @return 当前构建器
         * @throws IllegalArgumentException 安全类型不在支持范围内
         */
        @Override
        public ProcedureCreateBuilder securityType(String securityType) {
            if (securityType == null || securityType.isBlank()) {
                executeAs = null;
                return this;
            }
            String normalized = securityType.trim().toUpperCase(Locale.ROOT);
            switch (normalized) {
                case "DEFINER" -> executeAs = "OWNER";
                case "INVOKER" -> executeAs = "CALLER";
                default -> throw new IllegalArgumentException(
                        "SQL Server 安全类型仅支持 DEFINER / INVOKER，实际为: " + securityType);
            }
            return this;
        }

        /**
         * 设置过程描述。
         *
         * @param value 描述文本；空白表示不写扩展属性
         * @return 当前构建器
         */
        @Override
        public ProcedureCreateBuilder comment(String value) {
            comment = value;
            return this;
        }

        /**
         * 请求创建或替换已有过程。
         *
         * @return 当前构建器
         */
        @Override
        public ProcedureCreateBuilder orReplace() {
            orReplace = true;
            return this;
        }

        /**
         * 执行建过程 DDL，并从系统目录读回结果。
         *
         * @return 创建后的过程定义；定义体无权限读取时为 {@code null}
         * @throws IllegalArgumentException 参数或过程体违反 SQL Server 语法安全约束
         * @throws IllegalStateException    DDL 或扩展属性写入失败
         */
        @Override
        public ProcedureDef execute() {
            String rawBody = body.toString();
            if (rawBody.trim().isEmpty()) {
                throw new IllegalStateException("存储过程体不能为空");
            }
            if (containsBatchSeparator(rawBody)) {
                throw new IllegalArgumentException(
                        "存储过程体不能包含 sqlcmd 批处理分隔符 GO；JDBC 不支持该分隔符，请作为单批次 T-SQL 提交");
            }

            String schema = metaProcedure.resolveSchema(target.schema());
            String reference = quoteReference(schema, target.name());
            StringBuilder sql = new StringBuilder(orReplace
                    ? "CREATE OR ALTER PROCEDURE " : "CREATE PROCEDURE ").append(reference);
            if (!parameters.isEmpty()) {
                sql.append('\n').append(String.join(",\n", parameters));
            }
            if (executeAs != null) {
                sql.append("\nWITH EXECUTE AS ").append(executeAs);
            }
            sql.append("\nAS\n").append(rawBody);

            executeRaw(metaProcedure.metaData, (orReplace ? "创建或替换" : "创建") + "存储过程 "
                            + target.displayName(),
                    sql.toString());
            if (comment != null && !comment.trim().isEmpty()) {
                executePrepared(metaProcedure.metaData, "写入存储过程描述 " + target.displayName(), COMMENT_SQL,
                        argumentList(schema, target.name(), comment, schema, target.name(),
                                comment, schema, target.name()));
            }
            return metaProcedure.get(target.displayName());
        }

        /**
         * 追加一个参数声明。
         *
         * @param name      参数名
         * @param type      参数类型
         * @param direction 参数方向
         * @return 当前构建器
         */
        private ProcedureCreateBuilder parameter(String name, String type, String direction) {
            String normalizedDirection = direction == null
                    ? "" : direction.trim().toUpperCase(Locale.ROOT);
            if (!"IN".equals(normalizedDirection)
                    && !"OUT".equals(normalizedDirection)
                    && !"INOUT".equals(normalizedDirection)) {
                throw new IllegalArgumentException(
                        "SQL Server 过程参数方向仅支持 IN / OUT / INOUT，实际为: " + direction);
            }
            if (parameters.size() >= 2100) {
                throw new IllegalArgumentException("SQL Server 存储过程最多支持 2100 个参数");
            }
            String rendered = parameterName(name) + " " + checkParameterType(type);
            if (!"IN".equals(normalizedDirection)) {
                rendered += " OUTPUT";
            }
            parameters.add(rendered);
            return this;
        }
    }
}
