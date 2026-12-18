package com.chua.datalake.support.stage.ai;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.stage.StageSupport;

import java.util.Map;

/**
 * AI 过滤器：由模型判断这条数据是否保留。
 *
 * <pre>{@code
 * {"name": "ai", "instruction": "丢弃没有订单号的记录"}
 * {"name": "ai", "instruction": "只保留金额大于 100 的订单", "client": "reviewer"}
 * }</pre>
 *
 * <p>答案口径：以 {@code YES}/{@code NO}（也接受 {@code true}/{@code false}、
 * {@code {"keep": true}}）开头判定；无法判定一律丢弃并留痕，不静默放行。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("filter-ai")
public class AiFilter extends AbstractAiStageProcessor {

    @Override
    public String stage() {
        return "filter";
    }

    @Override
    protected String defaultInstruction() {
        return "判断这条数据是否应当保留；应当保留回答 YES，应当丢弃回答 NO。";
    }

    @Override
    protected boolean interpret(DataEnvelope envelope,
                                Map<String, Object> config,
                                Map<String, Object> data,
                                String answer) {
        Boolean keep = keepAnswer(answer);
        if (keep == null) {
            envelope.addTrace(traceTag() + " ai 丢弃：无法判定模型答案 " + shorten(answer));
            return false;
        }
        if (!keep) {
            envelope.addTrace(traceTag() + " ai 丢弃：" + StageSupport.str(config, "instruction", "模型判定不保留"));
        }
        return keep;
    }

    /**
     * 解析保留判定。
     *
     * @param answer 模型答案
     * @return true 保留 / false 丢弃 / null 无法判定
     */
    private Boolean keepAnswer(String answer) {
        String text = answer.trim();
        if (text.startsWith("{")) {
            Object decoded = jsonObject(text);
            if (decoded instanceof Map<?, ?> map) {
                for (String key : new String[]{"keep", "retain", "pass", "result"}) {
                    Object value = map.get(key);
                    if (value instanceof Boolean) {
                        return (Boolean) value;
                    }
                    if (value != null) {
                        return parseWord(String.valueOf(value));
                    }
                }
            }
            return null;
        }
        return parseWord(text);
    }

    /**
     * 解析 YES/NO 类词。
     *
     * @param text 文本
     * @return true / false / null
     */
    private Boolean parseWord(String text) {
        String head = text.length() > 24 ? text.substring(0, 24) : text;
        String upper = head.trim().toUpperCase();
        if (upper.startsWith("YES") || upper.startsWith("TRUE") || startsWithAny(upper, "KEEP", "PASS", "保留", "通过")) {
            return Boolean.TRUE;
        }
        if (upper.startsWith("NO") || upper.startsWith("FALSE") || startsWithAny(upper, "DROP", "REJECT", "丢弃", "拒绝")) {
            return Boolean.FALSE;
        }
        return null;
    }

    /**
     * 是否以任一候选前缀开头。
     *
     * @param text     已大写文本
     * @param prefixes 候选前缀
     * @return true 命中
     */
    private boolean startsWithAny(String text, String... prefixes) {
        for (String prefix : prefixes) {
            if (text.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 截断答案用于 trace。
     *
     * @param answer 答案
     * @return 不超过 80 字符的文本
     */
    private String shorten(String answer) {
        String text = answer.trim().replace('\n', ' ');
        return text.length() > 80 ? text.substring(0, 80) + "…" : text;
    }
}
