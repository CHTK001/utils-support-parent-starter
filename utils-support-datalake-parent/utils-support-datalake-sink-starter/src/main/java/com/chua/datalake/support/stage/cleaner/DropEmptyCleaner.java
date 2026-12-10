package com.chua.datalake.support.stage.cleaner;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 空值清洗器。
 *
 * <p>删除 null、空字符串、空集合等字段。默认处理全部字段；给出 {@code keys} 时只删这些字段。
 * 与过滤器不同，本段从不丢弃整条数据，只削减字段。</p>
 *
 * <pre>{@code
 * {"name": "drop-empty"}
 * {"name": "drop-empty", "keys": ["remark", "memo"]}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("cleaner-drop-empty")
public class DropEmptyCleaner implements StageProcessor {

    @Override
    public String stage() {
        return "cleaner";
    }

    @Override
    public String type() {
        return "drop-empty";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            return true;
        }
        Map<String, Object> target = new LinkedHashMap<>(parsed);
        List<Object> keys = StageSupport.list(config, "keys");
        if (keys.isEmpty()) {
            target.entrySet().removeIf(entry -> StageSupport.isEmptyValue(entry.getValue()));
        } else {
            for (Object key : keys) {
                String name = String.valueOf(key);
                if (StageSupport.isEmptyValue(target.get(name))) {
                    target.remove(name);
                }
            }
        }
        envelope.setParsed(target);
        return true;
    }
}
