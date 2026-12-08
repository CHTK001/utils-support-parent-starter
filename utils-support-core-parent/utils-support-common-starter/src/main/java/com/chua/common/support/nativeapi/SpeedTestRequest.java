package com.chua.common.support.nativeapi;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * 测速请求。
 *
 * @param targets      目标列表（非空）
 * @param duration     单个目标的持续时长
 * @param direction    测速方向
 * @param mode         输出模式
 * @param parallelism  并发测速数（&gt;0；超出目标数时按目标数收敛）
 * @author CH
 * @since 4.0.0.51
 */
public record SpeedTestRequest(List<SpeedTestTarget> targets,
                              Duration duration,
                              SpeedTestDirection direction,
                              SpeedTestMode mode,
                              int parallelism) {

    /**
     * 紧凑构造器：必填字段与并发数合法性。
     */
    public SpeedTestRequest {
        Objects.requireNonNull(targets, "targets 不能为空");
        targets = List.copyOf(targets);
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("duration 必须为正数");
        }
        if (direction == null) {
            throw new IllegalArgumentException("direction 不能为空");
        }
        if (mode == null) {
            throw new IllegalArgumentException("mode 不能为空");
        }
        if (parallelism <= 0) {
            throw new IllegalArgumentException("parallelism 必须为正数");
        }
        if (targets.isEmpty()) {
            throw new IllegalArgumentException("targets 不能为空");
        }
    }
}