package com.chua.common.support.ai.rerank;

import java.util.List;

/**
 * 重排响应。
 *
 * @param results 重排结果，按相关性从高到低排列
 * @param total   候选文档总数
 * @param model   实际使用的模型标识，可为 null
 * @author CH
 * @since 4.0.0.52
 */
public record RerankResponse(List<RerankResult> results, int total, String model) {

    /**
     * 紧凑构造器：结果列表做防御性拷贝。
     */
    public RerankResponse {
        results = results == null ? List.of() : List.copyOf(results);
        if (total < 0) {
            throw new IllegalArgumentException("候选文档总数不能为负: " + total);
        }
    }
}
