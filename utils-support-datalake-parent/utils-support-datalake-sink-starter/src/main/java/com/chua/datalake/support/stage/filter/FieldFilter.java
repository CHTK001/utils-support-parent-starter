package com.chua.datalake.support.stage.filter;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 字段条件过滤器。
 *
 * <p>按字段值与配置比较，不满足条件的数据被丢弃。字段支持点号路径（{@code user.name}）。</p>
 *
 * <pre>{@code
 * {"name": "field", "field": "status", "op": "eq", "value": "PAID"}
 * {"name": "field", "field": "amount", "op": "ge", "value": 100}
 * {"name": "field", "field": "email", "op": "regex", "value": "^.+@.+$"}
 * {"name": "field", "field": "tags", "op": "in", "value": ["hot", "new"]}
 * }</pre>
 *
 * <p>支持的 {@code op}：{@code eq}（默认）、{@code ne}、{@code contains}、
 * {@code startsWith}、{@code endsWith}、{@code exists}、{@code not-exists}、
 * {@code in}、{@code not-in}、{@code gt}、{@code ge}、{@code lt}、{@code le}、
 * {@code regex}。数值比较统一走 {@link BigDecimal}，避免 Integer/Long/Double 混比失准。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("filter-field")
public class FieldFilter implements StageProcessor {

    @Override
    public String stage() {
        return "filter";
    }

    @Override
    public String type() {
        return "field";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        String field = StageSupport.str(config, "field", null);
        if (field == null) {
            // 配置缺失属于编排错误，放行并留痕，避免整条管线因一个空参数静默丢光数据
            envelope.addTrace("[filter] field 未配置，本段放行");
            return true;
        }
        String op = StageSupport.str(config, "op", "eq").toLowerCase();
        Object expected = config == null ? null : config.get("value");
        Object actual = StageSupport.resolve(envelope.getParsed(), field);
        boolean pass = compare(op, actual, expected);
        if (!pass) {
            envelope.addTrace("[filter] field 丢弃：字段 " + field + " op=" + op + " 实际值=" + actual);
        }
        return pass;
    }

    /**
     * 按操作符比较字段值。
     *
     * @param op       操作符
     * @param actual   字段实际值
     * @param expected 配置期望值
     * @return true 表示通过
     */
    private boolean compare(String op, Object actual, Object expected) {
        switch (op) {
            case "exists":
                return actual != null;
            case "not-exists":
                return actual == null;
            case "ne":
                return !equalsValue(actual, expected);
            case "contains":
                return actual != null && String.valueOf(actual).contains(String.valueOf(expected));
            case "startswith":
                return actual != null && String.valueOf(actual).startsWith(String.valueOf(expected));
            case "endswith":
                return actual != null && String.valueOf(actual).endsWith(String.valueOf(expected));
            case "in":
                return inList(actual, expected);
            case "not-in":
                return !inList(actual, expected);
            case "gt":
                return numeric(actual, expected) > 0;
            case "ge":
                return numeric(actual, expected) >= 0;
            case "lt":
                return numeric(actual, expected) < 0;
            case "le":
                return numeric(actual, expected) <= 0;
            case "regex":
                return actual != null && Pattern.compile(String.valueOf(expected))
                        .matcher(String.valueOf(actual)).find();
            case "eq":
            default:
                return equalsValue(actual, expected);
        }
    }

    /**
     * 等值比较：都按字符串比对，覆盖 DSL 与数据库类型不一致的常见场景。
     *
     * @param actual   实际值
     * @param expected 期望值
     * @return true 表示相等
     */
    private boolean equalsValue(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return actual == expected;
        }
        return String.valueOf(actual).equals(String.valueOf(expected));
    }

    /**
     * 集合成员判定。
     *
     * @param actual   实际值
     * @param expected 期望集合（可为单值）
     * @return true 表示命中
     */
    private boolean inList(Object actual, Object expected) {
        if (actual == null) {
            return false;
        }
        Collection<?> values = expected instanceof Collection
                ? (Collection<?>) expected
                : List.of(expected);
        String actualText = String.valueOf(actual);
        return values.stream().anyMatch(value -> actualText.equals(String.valueOf(value)));
    }

    /**
     * 数值比较，非数值返回 0（等于），由调用方语义决定去留。
     *
     * @param actual   实际值
     * @param expected 期望值
     * @return 比较结果
     */
    private int numeric(Object actual, Object expected) {
        try {
            return new BigDecimal(String.valueOf(actual)).compareTo(new BigDecimal(String.valueOf(expected)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
