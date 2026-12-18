package com.chua.datalake.support.stage.ai;

import com.chua.datalake.support.model.DataEnvelope;

import java.util.Map;

/**
 * 以 JSON 对象为输出的 AI 处理段基类（parser / cleaner / standardizer 共用）。
 *
 * <p>模型必须返回一个 JSON 对象；答案解析失败即丢弃该条数据并留痕（fail-closed），
 * 不把半成品交给下游。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public abstract class AbstractAiJsonStageProcessor extends AbstractAiStageProcessor {

    @Override
    protected boolean interpret(DataEnvelope envelope,
                                Map<String, Object> config,
                                Map<String, Object> data,
                                String answer) {
        Map<String, Object> updated = jsonObject(answer);
        if (updated == null || updated.isEmpty()) {
            envelope.addTrace(traceTag() + " ai 丢弃：模型未返回 JSON 对象");
            return false;
        }
        return applyFields(envelope, config, data, updated);
    }
}
