package com.chua.common.support.ai.moderation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 审核结果。
 *
 * @param flagged    是否命中任一违规分类
 * @param categories 分类标识到得分的映射
 * @param maxScore   最高分类得分
 * @param model      实际使用的模型标识，可为 null
 * @author CH
 * @since 4.0.0.52
 */
public record ModerationResult(boolean flagged, Map<String, Double> categories, double maxScore, String model) {

    /**
     * 紧凑构造器：分类表做防御性拷贝；得分越界时收敛到 [0,1]。
     */
    public ModerationResult {
        Map<String, Double> copy = new LinkedHashMap<>();
        if (categories != null) {
            categories.forEach((key, value) -> {
                if (key != null && value != null && Double.isFinite(value)) {
                    copy.put(key, Math.max(0d, Math.min(1d, value)));
                }
            });
        }
        categories = Collections.unmodifiableMap(copy);
        if (!Double.isFinite(maxScore)) {
            maxScore = 0d;
        }
        maxScore = Math.max(0d, Math.min(1d, maxScore));
    }
}
