package com.chua.common.support.ai.rerank;

/**
 * 单条重排结果。
 *
 * @param index    候选文档在入参列表中的下标
 * @param score    相关性分数，越大越相关
 * @param document 候选文档原文，可为 null
 * @author CH
 * @since 4.0.0.52
 */
public record RerankResult(int index, double score, String document) {

    /**
     * 紧凑构造器：下标不得为负。
     *
     * @throws IllegalArgumentException 下标为负
     */
    public RerankResult {
        if (index < 0) {
            throw new IllegalArgumentException("重排结果下标不能为负: " + index);
        }
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("重排分数必须为有限数: " + score);
        }
    }
}
