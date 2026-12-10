package com.chua.datalake.support.stage.standardizer;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 字段名小写标准化器。
 *
 * <p>把全部字段名转成小写，消除不同采集源的命名大小写差异；{@code skip} 列出的字段保持原样。
 * 两个字段折叠成同名时后出现的值覆盖前者（按字段遍历顺序）。</p>
 *
 * <pre>{@code
 * {"name": "lowercase-keys"}
 * {"name": "lowercase-keys", "skip": ["traceId"]}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("standardizer:lowercase-keys")
public class LowercaseKeysStandardizer implements StageProcessor {

    @Override
    public String stage() {
        return "standardizer";
    }

    @Override
    public String type() {
        return "lowercase-keys";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope.getParsed();
        if (parsed == null || parsed.isEmpty()) {
            return true;
        }
        List<Object> skip = StageSupport.list(config, "skip").stream()
                .map(String::valueOf)
                .toList();
        Map<String, Object> target = new LinkedHashMap<>();
        parsed.forEach((key, value) -> {
            if (key == null) {
                return;
            }
            String mapped = skip.contains(key) ? key : key.toLowerCase();
            if (mapped.equals(key)) {
                target.put(key, value);
                return;
            }
            if (target.containsKey(mapped)) {
                envelope.addTrace("[standardizer] lowercase-keys 字段冲突：" + key + " 覆盖 " + mapped);
            }
            target.put(mapped, value);
        });
        envelope.setParsed(target);
        return true;
    }
}
