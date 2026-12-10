package com.chua.datalake.support.stage.cleaner;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 首尾空白清洗器。
 *
 * <p>对字符串字段去掉首尾空白；不指定 {@code keys} 时处理全部字段，指定时只处理列出的字段。
 * 非字符串值原样保留。</p>
 *
 * <pre>{@code
 * {"name": "trim"}
 * {"name": "trim", "keys": ["name", "address"]}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("cleaner:trim")
public class TrimCleaner implements StageProcessor {

    @Override
    public String stage() {
        return "cleaner";
    }

    @Override
    public String type() {
        return "trim";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            return true;
        }
        // 信封里的 Map 可能是不可变实现（Map.of / List.of 场景），统一复制后再改，
        // 避免 UnsupportedOperationException 把一条正常数据变成管线异常
        Map<String, Object> target = new LinkedHashMap<>(parsed);
        List<Object> keys = StageSupport.list(config, "keys");
        if (keys.isEmpty()) {
            target.replaceAll((key, value) -> trimValue(value));
        } else {
            for (Object key : keys) {
                String name = String.valueOf(key);
                if (target.containsKey(name)) {
                    target.put(name, trimValue(target.get(name)));
                }
            }
        }
        envelope.setParsed(target);
        return true;
    }

    /**
     * 字符串去首尾空白，其它类型原样返回。
     *
     * @param value 字段值
     * @return 清洗后的值
     */
    private Object trimValue(Object value) {
        if (value instanceof String) {
            return ((String) value).trim();
        }
        return value;
    }
}
