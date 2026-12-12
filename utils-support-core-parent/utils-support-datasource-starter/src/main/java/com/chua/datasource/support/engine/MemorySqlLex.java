package com.chua.datasource.support.engine;

import com.chua.common.support.collection.wrap.Wraps;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import com.chua.common.support.reflection.ReflectUtils;

/**
 * SQL 词法扫描与行访问工具。
 *
 * @author CH
 * @since 4.0.0.42
 */
final class MemorySqlLex {

    /**
     * 内存sqllex。
     */
    private MemorySqlLex() {
    }

    /**
     * 将 SQL 切分为 令牌：标识符 / 数字 / '字符串' / 运算符（含 &lt;= &gt;= &lt;&gt;）/ 括号逗号星号问号。
     */
    static final class TokenStream {

        /**
         * 令牌 序列
        */
        private final List<String> tokens;

        /**
         * 当前读取位置
        */
        private int pos;

        /**
         * 构造词法流并完成全量切分。
         * @param sql 原始 SQL 文本
         * @return 返回值
        */
        TokenStream(String sql) {
            this.tokens = tokenize(sql);
        }

        /**
         * 是否已读到末尾。
         *
         * @return true 表示无剩余 令牌
         */
        boolean eof() {
            return pos >= tokens.size();
        }

        /**
         * 预览当前 令牌（不消费）。
         *
         * @return 当前 令牌
         */
        String peek() {
            if (eof()) {
                throw new IllegalArgumentException("意外的语句结尾");
            }
            return tokens.get(pos);
        }

        /**
         * 消费并返回当前 令牌。
         *
         * @return 当前 令牌
         */
        String next() {
            if (eof()) {
                throw new IllegalArgumentException("意外的语句结尾");
            }
            return tokens.get(pos++);
        }

        /**
         * 将 SQL 切分为 令牌：标识符 / 数字 / '字符串' / 运算符（含 &lt;= &gt;= &lt;&gt;）/ 括号逗号星号问号。
         *
         * @param sql 原始文本
         * @return token 列表
         */
        private static List<String> tokenize(String sql) {
            java.util.List<String> out = Wraps.list();
            int i = 0;
            int n = sql.length();
            while (i < n) {
                char c = sql.charAt(i);
                if (Character.isWhitespace(c)) {
                    i++;
                    continue;
                }
                if (c == '\'') {
                    int end = sql.indexOf('\'', i + 1);
                    if (end < 0) {
                        throw new IllegalArgumentException("字符串未闭合");
                    }
                    out.add(sql.substring(i, end + 1));
                    i = end + 1;
                    continue;
                }
                if (c == '<' && i + 1 < n && sql.charAt(i + 1) == '=') {
                    out.add("<=");
                    i += 2;
                    continue;
                }
                if (c == '>' && i + 1 < n && sql.charAt(i + 1) == '=') {
                    out.add(">=");
                    i += 2;
                    continue;
                }
                if (c == '<' && i + 1 < n && sql.charAt(i + 1) == '>') {
                    out.add("<>");
                    i += 2;
                    continue;
                }
                // != 必须作为整体令牌：若把 '!' 单独切出，后续会得到 "!" 与 "="
                // 两个令牌，consumeOperator 只认 "!="，于是 age != ? 直接报
                // 「不支持的运算符: !」—— SQL 标准的不等值写法在原生通道不可用。
                if (c == '!' && i + 1 < n && sql.charAt(i + 1) == '=') {
                    out.add("!=");
                    i += 2;
                    continue;
                }
                if (c == '(' || c == ')' || c == ',' || c == '*' || c == '?' || c == '='
                        || c == '<' || c == '>') {
                    out.add(String.valueOf(c));
                    i++;
                    continue;
                }
                int start = i;
                while (i < n && !Character.isWhitespace(sql.charAt(i)) && ",()*?=<>!".indexOf(sql.charAt(i)) < 0
                        && sql.charAt(i) != '\'') {
                    i++;
                }
                if (i == start) {
                    throw new IllegalArgumentException("无法识别的字符: " + c);
                }
                out.add(sql.substring(start, i));
            }
            return out;
        }
    }

    /**
     * SQL LIKE 语义匹配，全包内统一实现，避免三处副本各自漂移。
     *
     * <p>{@code %} 匹配任意长度字符序列（含空串），{@code _} 匹配恰好一个字符，
     * 不区分大小写；模式或值任一为 {@code null} 时返回 false（SQL 中 NULL 参与
     * LIKE 结果不为真）。</p>
     *
     * <p>实现采用「记录最近一个 {@code %} 的回溯点」的单遍贪心算法，
     * 命中 {@code %} 时只推进模式游标、不推进值游标，值游标仅在普通字符或
     * {@code _} 匹配成功时前进；失配时回退到回溯点后一格重试。
     * 该点很关键：若在 {@code %} 处同时推进值游标，{@code %x%%} 这类由
     * 「包装值」生成的模式会在首字符即失配后耗尽值游标，返回错误的 false。</p>
     *
     * @param value   待匹配的字段值
     * @param pattern LIKE 模式
     * @return 是否匹配
     */
    static boolean like(String value, String pattern) {
        if (value == null || pattern == null) {
            return false;
        }
        String v = value.toLowerCase(java.util.Locale.ROOT);
        String p = pattern.toLowerCase(java.util.Locale.ROOT);
        int vi = 0;
        int pi = 0;
        int vStar = -1;
        int pStar = -1;
        int vLen = v.length();
        int pLen = p.length();
        while (vi < vLen) {
            if (pi < pLen && (p.charAt(pi) == '_' || p.charAt(pi) == v.charAt(vi))) {
                vi++;
                pi++;
            } else if (pi < pLen && p.charAt(pi) == '%') {
                vStar = vi;
                pStar = pi;
                pi++;
            } else if (vStar >= 0) {
                // 回退：让上一个 % 多吞一个字符，从其后一位继续尝试
                vi = ++vStar;
                pi = pStar + 1;
            } else {
                return false;
            }
        }
        // 值已耗尽，模式尾部若只剩 % 仍算匹配
        while (pi < pLen && p.charAt(pi) == '%') {
            pi++;
        }
        return pi >= pLen;
    }

    /**
     * 行访问器：行可为 映射（列名忽略大小写）或 Bean（getter 反射）。
     */
    static final class RowAccessor {

        /**
         * rowaccessor。
         * @return RowAccessor的结果
         */
        private RowAccessor() {
        }

        /**
         * 读取行中指定列的值。
         *
         * @param row       行对象
         * @param column    列名
         * @return 值，缺失返回 空
         */
        static Object value(Object row, String column) {
            if (row instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) row;
                Object direct = m.get(column);
                if (direct != null) {
                    return direct;
                }
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (String.valueOf(e.getKey()).equalsIgnoreCase(column)) {
                        return e.getValue();
                    }
                }
                return null;
            }
            try {
                return ReflectUtils.invoke(row, getterName(column), Object.class);
            } catch (Exception e) {
                try {
                    return ReflectUtils.invoke(row,
                            "get" + Character.toUpperCase(column.charAt(0)) + column.substring(1), Object.class);
                } catch (Exception ex) {
                    return null;
                }
            }
        }

        /**
         * 输出行的全部列。
         *
         * @param row 行对象
         * @return 列名到值的有序映射
         */
        static Map<String, Object> allColumns(Object row) {
            Map<String, Object> out = Wraps.linkedMap();
            if (row instanceof Map) {
                for (Map.Entry<?, ?> e : ((Map<?, ?>) row).entrySet()) {
                    out.put(String.valueOf(e.getKey()), e.getValue());
                }
                return out;
            }
            for (Method m : row.getClass().getMethods()) {
                if (m.getParameterCount() != 0 || m.getDeclaringClass() == Object.class) {
                    continue;
                }
                String n = m.getName();
                try {
                    if (n.startsWith("get") && n.length() > 3) {
                        out.put(Character.toLowerCase(n.charAt(3)) + n.substring(4),
                                ReflectUtils.invoke(row, n, Object.class));
                    } else if (n.startsWith("is") && n.length() > 2) {
                        out.put(Character.toLowerCase(n.charAt(2)) + n.substring(3),
                                ReflectUtils.invoke(row, n, Object.class));
                    }
                } catch (Exception ignored) {
                    // 单个属性读取失败不影响整体投影
                }
            }
            return out;
        }

        /**
         * 向行写入列值（映射 忽略大小写覆盖；Bean 走 setter）。
         *
         * <p>Bean 分支委托 {@link MethodCache#setValue}：那里有「形参类型收敛」
         * （SQL 字面量解析出的整数是 {@link Long}，实体 setter 普遍接收
         * {@code Integer}/{@code int}）与 setter/字段级兜底。此前本方法按
         * {@code value.getClass()} 直接反射调用 setter，Long 赋给
         * {@code setAge(Integer)} 会失败且被静默吞掉 —— 表现为
         * 「更新语句成功执行但数据没变」，是本类最危险的一类缺陷。</p>
         *
         * <p>写入前先确认存在可写属性：无 setter 且无同名字段时返回 false，
         * 让调用方能统计真实影响行数，而不是把「什么都没写进去」当成成功。</p>
         *
         * <p>Map 分支同样不凭空新增列：列名不在现有键集合时返回 false。
         * 否则 {@code update t set nope = 1} 会给每行新增一个 {@code nope} 列并误报影响行数，
         * 与标准 SQL「列不存在即报错」的语义不一致。</p>
         *
         * @param row    行对象
         * @param column 列名
         * @param value  值
         * @return 是否写入成功
         */
        @SuppressWarnings("unchecked")
        static boolean setValue(Object row, String column, Object value) {
            if (row instanceof Map) {
                Map<Object, Object> m = (Map<Object, Object>) (Map<?, ?>) row;
                for (Map.Entry<?, ?> e : ((Map<?, ?>) row).entrySet()) {
                    if (String.valueOf(e.getKey()).equalsIgnoreCase(column)) {
                        m.put(e.getKey(), value);
                        return true;
                    }
                }
                return false;
            }
            String camel = toCamelCase(column);
            if (!hasWritableProperty(row.getClass(), camel) && !hasWritableProperty(row.getClass(), column)) {
                return false;
            }
            MethodCache.setValue(row, camel, value);
            return true;
        }

        /**
         * 判断类型是否存在可通过 setter 或字段写入的属性。
         *
         * @param type  目标类型
         * @param field 属性名（驼峰）
         * @return 存在可写属性返回 true
         */
        private static boolean hasWritableProperty(Class<?> type, String field) {
            String setterName = "set" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
            for (Method m : type.getMethods()) {
                if (m.getParameterCount() == 1 && m.getName().equals(setterName)) {
                    return true;
                }
            }
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getName().equals(field) && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        return true;
                    }
                }
            }
            return false;
        }

        /**
         * 转为 camel 大小写（下划线分隔 → 驼峰）。
         *
         * @param name 列名
         * @return 驼峰名
         */
        private static String toCamelCase(String name) {
            StringBuilder sb = new StringBuilder();
            boolean upper = false;
            for (char c : name.toCharArray()) {
                if (c == '_') {
                    upper = true;
                } else if (upper) {
                    sb.append(Character.toUpperCase(c));
                    upper = false;
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        /**
         * 映射 行转 Bean 实例（反射 setter 注入）。
         *
         * @param row     结果行
         * @param rowType 目标类型
         * @param <T>     类型
         * @return 实例
         */
        static <T> T toBean(Map<String, Object> row, Class<T> rowType) {
            try {
                T instance = ReflectUtils.instantiate(rowType);
                for (Map.Entry<String, Object> e : row.entrySet()) {
                    setValue(instance, e.getKey(), e.getValue());
                }
                return instance;
            } catch (Exception ex) {
                throw new IllegalStateException("Map 转 bean 失败: " + rowType.getName(), ex);
            }
        }

        /**
         * 由列名推导 getter 方法名。
         *
         * @param column 列名
         * @return getter 名
         */
        private static String getterName(String column) {
            if (column.startsWith("is") && column.length() > 2) {
                return column;
            }
            return "get" + Character.toUpperCase(column.charAt(0)) + column.substring(1);
        }
    }
}
