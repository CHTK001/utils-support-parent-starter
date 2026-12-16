package com.chua.datalake.support.model;

import java.time.LocalDateTime;

/**
 * 配置版本行（管线 DSL 等业务配置的历史版本）。
 *
 * <p>每次 {@code saveConfigVersion} 追加一行、版本号在业务键内递增，
 * 不覆盖旧行；回滚 = 取最新版本（或指定版本）再存一版。审计字段（操作人/时间）
 * 与内容原文一起存，不另建审计表。</p>
 *
 * @param bizKey    业务键（如 pipelineId）
 * @param version   版本号（业务键内从 1 起）
 * @param content   配置原文
 * @param operator  操作人，可为空
 * @param createdAt 保存时刻
 * @author CH
 * @since 4.0.0.52
 */
public record DeltaConfigVersion(String bizKey, long version, String content, String operator,
                                 LocalDateTime createdAt) {
}
