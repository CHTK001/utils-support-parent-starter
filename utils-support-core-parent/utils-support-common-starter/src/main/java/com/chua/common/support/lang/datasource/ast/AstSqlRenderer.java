package com.chua.common.support.lang.datasource.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * AST → 参数化 SQL 渲染器。
 *
 * @author CH
 * @since 4.0.0.56
 */
public final class AstSqlRenderer {

    private AstSqlRenderer() {
    }

    /**
     * 渲染为参数化 SQL 与按序参数。
     *
     * @param statement AST 语句
     * @param parameters 绑定参数（与 {@link AstExpr.Parameter#index()} 对应）
     * @return SQL 文本
     */
    public static String render(AstStatement statement, List<Object> parameters) {
        Renderer renderer = new Renderer(parameters);
        return renderer.render(statement);
    }

    /**
     * 渲染器。
     */
    private static final class Renderer {

        private final List<Object> parameters;

        private Renderer(List<Object> parameters) {
            this.parameters = parameters;
        }

        private String render(AstStatement statement) {
            return switch (statement) {
                case AstStatement.Select s -> select(s);
                case AstStatement.Insert i -> insert(i);
                case AstStatement.Update u -> update(u);
                case AstStatement.Delete d -> delete(d);
            };
        }

        private String select(AstStatement.Select s) {
            StringBuilder sb = new StringBuilder("SELECT ");
            if (s.projections().isEmpty() || s.projections().size() == 1
                    && s.projections().get(0).expr() instanceof AstExpr.Star) {
                sb.append('*');
            } else {
                for (int i = 0; i < s.projections().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    AstStatement.Projection p = s.projections().get(i);
                    sb.append(expr(p.expr()));
                    if (p.alias() != null) {
                        sb.append(" AS ").append(p.alias());
                    }
                }
            }
            sb.append(" FROM ").append(s.table());
            if (s.alias() != null) {
                sb.append(' ').append(s.alias());
            }
            for (AstStatement.Join join : s.joins()) {
                sb.append(' ').append(joinSql(join.kind())).append(' ').append(join.table());
                if (join.alias() != null) {
                    sb.append(' ').append(join.alias());
                }
                if (join.on() != null) {
                    sb.append(" ON ").append(predicate(join.on()));
                }
            }
            if (s.where() != null) {
                sb.append(" WHERE ").append(predicate(s.where()));
            }
            if (!s.groupBy().isEmpty()) {
                sb.append(" GROUP BY ");
                for (int i = 0; i < s.groupBy().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(expr(s.groupBy().get(i)));
                }
            }
            if (s.having() != null) {
                sb.append(" HAVING ").append(predicate(s.having()));
            }
            if (!s.orderBy().isEmpty()) {
                sb.append(" ORDER BY ");
                for (int i = 0; i < s.orderBy().size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    AstStatement.Order o = s.orderBy().get(i);
                    sb.append(expr(o.expr())).append(o.desc() ? " DESC" : " ASC");
                }
            }
            if (s.limit() > 0) {
                sb.append(" LIMIT ").append(s.limit());
                if (s.offset() > 0) {
                    sb.append(" OFFSET ").append(s.offset());
                }
            }
            return sb.toString();
        }

        /**
         * JOIN 符号 → SQL 关键字。
         *
         * @param kind 关联符号
         * @return SQL 关键字
         */
        private static String joinSql(String kind) {
            return switch (kind) {
                case ">", "LEFT" -> "LEFT JOIN";
                case "<", "RIGHT" -> "RIGHT JOIN";
                case "<>", "INNER" -> "INNER JOIN";
                case "><", "FULL" -> "FULL OUTER JOIN";
                default -> throw new IllegalArgumentException("不支持的 JOIN 类型: " + kind);
            };
        }

        private String insert(AstStatement.Insert i) {
            StringBuilder sb = new StringBuilder("INSERT INTO ").append(i.table())
                    .append(" (").append(String.join(", ", i.columns())).append(") VALUES ");
            for (int r = 0; r < i.rows().size(); r++) {
                if (r > 0) {
                    sb.append(", ");
                }
                sb.append('(');
                List<AstExpr> row = i.rows().get(r);
                for (int c = 0; c < row.size(); c++) {
                    if (c > 0) {
                        sb.append(", ");
                    }
                    sb.append(expr(row.get(c)));
                }
                sb.append(')');
            }
            return sb.toString();
        }

        private String update(AstStatement.Update u) {
            StringBuilder sb = new StringBuilder("UPDATE ").append(u.table()).append(" SET ");
            boolean first = true;
            for (Map.Entry<String, AstExpr> entry : u.assignments().entrySet()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(entry.getKey()).append(" = ").append(expr(entry.getValue()));
            }
            if (u.where() != null) {
                sb.append(" WHERE ").append(predicate(u.where()));
            }
            return sb.toString();
        }

        private String delete(AstStatement.Delete d) {
            StringBuilder sb = new StringBuilder("DELETE FROM ").append(d.table());
            if (d.where() != null) {
                sb.append(" WHERE ").append(predicate(d.where()));
            }
            return sb.toString();
        }

        private String predicate(AstPredicate p) {
            return switch (p) {
                case AstPredicate.Compare c -> expr(c.left()) + " " + c.op() + " " + expr(c.right());
                case AstPredicate.In in -> {
                    StringBuilder sb = new StringBuilder(expr(in.expr()))
                            .append(in.negated() ? " NOT IN " : " IN ");
                    if (in.values() instanceof AstExpr.SubQuery sub) {
                        yield sb.append('(').append(render(sub.statement())).append(')').toString();
                    }
                    List<AstExpr> values = in.values() instanceof AstExpr.Function f ? f.args() : List.of(in.values());
                    if (values.isEmpty()) {
                        yield in.negated() ? "1 = 1" : "1 = 0";
                    }
                    sb.append('(');
                    for (int i = 0; i < values.size(); i++) {
                        if (i > 0) {
                            sb.append(", ");
                        }
                        sb.append(expr(values.get(i)));
                    }
                    yield sb.append(')').toString();
                }
                case AstPredicate.Between b -> {
                    String op = b.negated() ? "NOT BETWEEN" : "BETWEEN";
                    yield "(" + expr(b.expr()) + " " + op + " " + expr(b.lower())
                            + " AND " + expr(b.upper()) + ")";
                }
                case AstPredicate.IsNull n -> expr(n.expr()) + (n.negated() ? " IS NOT NULL" : " IS NULL");
                case AstPredicate.Logic logic -> {
                    if ("NOT".equalsIgnoreCase(logic.op())) {
                        yield "(NOT " + predicate(logic.items().get(0)) + ")";
                    }
                    List<String> parts = new ArrayList<>();
                    for (AstPredicate item : logic.items()) {
                        parts.add(predicate(item));
                    }
                    yield "(" + String.join(" " + logic.op() + " ", parts) + ")";
                }
                case AstPredicate.Exists e -> (e.negated() ? "NOT EXISTS (" : "EXISTS (")
                        + render(e.statement()) + ")";
            };
        }

        private String expr(AstExpr e) {
            return switch (e) {
                case AstExpr.Column c -> c.table() == null ? c.name() : c.table() + "." + c.name();
                case AstExpr.Literal l -> {
                    if (l.value() instanceof String text) {
                        yield "'" + text.replace("'", "''") + "'";
                    }
                    if (l.value() == null) {
                        yield "NULL";
                    }
                    if (l.value() instanceof Boolean b) {
                        yield b ? "TRUE" : "FALSE";
                    }
                    yield String.valueOf(l.value());
                }
                case AstExpr.Parameter p -> "?";
                case AstExpr.Star ignored -> "*";
                case AstExpr.Function f -> {
                    if ("IN_LIST".equals(f.name())) {
                        yield String.join(", ", f.args().stream().map(this::expr).toList());
                    }
                    yield f.name() + "(" + String.join(", ",
                            f.args().stream().map(this::expr).toList()) + ")";
                }
                case AstExpr.Binary b -> "(" + expr(b.left()) + " " + b.op() + " " + expr(b.right()) + ")";
                case AstExpr.SubQuery s -> "(" + render(s.statement()) + ")";
            };
        }
    }
}
