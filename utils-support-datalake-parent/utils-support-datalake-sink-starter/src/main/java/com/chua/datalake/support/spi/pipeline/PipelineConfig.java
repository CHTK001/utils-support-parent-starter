package com.chua.datalake.support.spi.pipeline;

import com.chua.common.support.collection.wrap.Wraps;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 管线配置模型，描述整条 pipeline 的阶段与 动作。
 *
 * <p>配置结构为 JSON-DSL 解析后的 results：</p>
 * <pre>{@code
 * {
 *   "id": "pipeline-001",
 *   "stages": {
 *     "default": {
 *       "filter": [{"name": "null-filter"}],
 *       "parser": [{"name": "json"}],
 *       "sink": [
 *         {"type": "jdbc"},
 *         {"type": "realtime"}
 *       ]
 *     }
 *   }
 * }
 * }</pre>
 *
 * @author CH
 * @since 4.0.0.42
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineConfig {

    /**
     * 管线唯一标识
     */
    private String id;

    /**
     * Stage → 动作 映射；键 "默认" 为默认路由
     */
    private Map<String, PipelineStageConfig> stages = Wraps.map();

    /**
     * 返回无信息时的空配置
     * @return 空的结果
     */
    public static PipelineConfig empty() {
        PipelineConfig cfg = new PipelineConfig();
        cfg.setStages(Collections.singletonMap("default", new PipelineStageConfig()));
        return cfg;
    }

    /**
     * 单阶段配置 = {"过滤器": [], "parser": [], "清洁剂": [], "standardizer": [], "sink": []}
     * @author CH
     * @since 4.0.0
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PipelineStageConfig {

        /**
         * 过滤器列表
         */
        private List<Map<String, Object>> filter = Collections.emptyList();

        /**
         * 解析器列表
         */
        private List<Map<String, Object>> parser = Collections.emptyList();

        /**
         * 清洗器列表
         */
        private List<Map<String, Object>> cleaner = Collections.emptyList();

        /**
         * 标准化器列表
         */
        private List<Map<String, Object>> standardizer = Collections.emptyList();

        /**
         * 决策段列表（编排决策节点）：在标准化之后、Sink 之前执行。
         * 每项至少包含 {@code name}（问题名）与 {@code instructions}（题面），
         * 题型由 {@code type}（noul/choice/score）决定；其余键为该题型参数。
         */
        private List<Map<String, Object>> decision = Collections.emptyList();

        /**
         * 下沉 sink 列表
         */
        private List<Map<String, Object>> sink = Collections.emptyList();
    }
}
