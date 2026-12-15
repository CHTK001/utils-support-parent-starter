package com.chua.common.support.lang.datasource.engine.cdc;

import java.util.List;

/**
 * CDC 可用性探测结果（纯数据载体，与 spring 层 datapool 的同名契约字段对齐）。
 *
 * <p>之所以把「不可用原因」与「修复建议」拆开：原因是现状陈述（{@code binlog_format=STATEMENT}），
 * 建议是可执行动作（{@code 设为 ROW 并重启}），调用方能据此给出下一步。</p>
 *
 * @param available 是否可用
 * @param kind      捕获方式标识（如 {@code mysql-binlog}）；不可用时为 null
 * @param detail    一句话结论
 * @param reasons   不可用原因列表（可用时空）
 * @param hints     修复建议列表（不可用时非空优先）
 * @param checks    逐项检查明细
 */
public record CdcCapability(boolean available, String kind, String detail,
                            List<String> reasons, List<String> hints, List<Check> checks) {

    public CdcCapability {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        hints = hints == null ? List.of() : List.copyOf(hints);
        checks = checks == null ? List.of() : List.copyOf(checks);
    }

    /** 构造「可用」结果。 */
    public static CdcCapability available(String kind, String detail, List<Check> checks) {
        return new CdcCapability(true, kind, detail, List.of(), List.of(), checks);
    }

    /** 构造「不可用」结果。 */
    public static CdcCapability unavailable(String detail, List<String> reasons,
                                            List<String> hints, List<Check> checks) {
        return new CdcCapability(false, null, detail, reasons, hints, checks);
    }

    /**
     * 单项检查明细。
     *
     * @param name    检查项名（如 {@code log_bin}）
     * @param passed  是否通过
     * @param actual  实际值（缺失为 null）
     * @param expect  期望值说明
     */
    public record Check(String name, boolean passed, String actual, String expect) {
    }
}
