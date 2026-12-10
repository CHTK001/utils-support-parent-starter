package com.chua.datalake.support.stage.filter;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.util.Map;

/**
 * 空数据过滤器。
 *
 * <p>丢弃没有业务内容的数据：{@code parsed} 为 null 或空 Map。默认只要还有任意一个
 * 非空值就放行；参数 {@code allEmpty=true} 时要求<b>所有</b>字段都为空才丢弃。</p>
 *
 * <pre>{@code
 * {"name": "null"}                       // parsed 全空即丢弃
 * {"name": "null", "allEmpty": true}     // 全部字段为空才丢弃
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("filter:null")
public class NullFilter implements StageProcessor {

    @Override
    public String stage() {
        return "filter";
    }

    @Override
    public String type() {
        return "null";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope.getParsed();
        boolean allEmpty = StageSupport.bool(config, "allEmpty", false);
        boolean drop;
        if (parsed == null || parsed.isEmpty()) {
            drop = true;
        } else if (allEmpty) {
            drop = parsed.values().stream().allMatch(StageSupport::isEmptyValue);
        } else {
            drop = parsed.values().stream().noneMatch(value -> !StageSupport.isEmptyValue(value));
        }
        if (drop) {
            envelope.addTrace("[filter] null 丢弃：数据为空");
        }
        return !drop;
    }
}
