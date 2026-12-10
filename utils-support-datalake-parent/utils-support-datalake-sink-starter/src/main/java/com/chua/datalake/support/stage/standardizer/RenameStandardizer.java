package com.chua.datalake.support.stage.standardizer;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.datalake.support.model.DataEnvelope;
import com.chua.datalake.support.spi.stage.StageProcessor;
import com.chua.datalake.support.stage.StageSupport;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 字段重命名标准化器。
 *
 * <p>把不同来源的字段统一成同一套名称。参数 {@code mapping} 为「原名 → 新名」，
 * {@code dropSource=false} 时保留原字段（默认删除）。目标字段已存在时以源值覆盖，
 * 保证重命名是幂等的「以映射为准」。</p>
 *
 * <pre>{@code
 * {"name": "rename", "mapping": {"user_id": "userId", "user_name": "userName"}}
 * {"name": "rename", "mapping": {"tel": "phone"}, "dropSource": false}
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.51
 */
@Spi("standardizer-rename")
public class RenameStandardizer implements StageProcessor {

    @Override
    public String stage() {
        return "standardizer";
    }

    @Override
    public String type() {
        return "rename";
    }

    @Override
    public boolean process(DataEnvelope envelope, Map<String, Object> config) {
        Map<String, Object> parsed = envelope.getParsed();
        Map<String, Object> mapping = StageSupport.map(config, "mapping");
        if (parsed == null || parsed.isEmpty() || mapping.isEmpty()) {
            return true;
        }
        boolean dropSource = StageSupport.bool(config, "dropSource", true);
        Map<String, Object> target = new LinkedHashMap<>(parsed);
        mapping.forEach((source, destination) -> {
            String from = String.valueOf(source);
            String to = String.valueOf(destination);
            if (from.equals(to) || !target.containsKey(from)) {
                return;
            }
            target.put(to, target.get(from));
            if (dropSource) {
                target.remove(from);
            }
        });
        envelope.setParsed(target);
        return true;
    }
}
