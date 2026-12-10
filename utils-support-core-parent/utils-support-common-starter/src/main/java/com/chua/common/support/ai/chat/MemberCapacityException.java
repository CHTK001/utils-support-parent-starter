package com.chua.common.support.ai.chat;

/**
 * 成员本地配额/并发已满（不是上游错误，也不是取消）。
 *
 * <p>策略层据此<b>换下一个成员</b>，不应把该成员计入冷却，也不应把「全部成员都满」
 * 当成上游失败。与 {@link LocalCapacityException} 语义同级（都属本地准入失败），
 * 但后者是 final 且文案固定为供应商级，故单独成类。</p>
 *
 * @author CH
 * @since 4.0.0.52
 */
public class MemberCapacityException extends IllegalStateException {

    /** 该成员当时的上限。 */
    private final int limit;

    /**
     * 构造。
     *
     * @param limit 成员上限
     */
    public MemberCapacityException(int limit) {
        super("成员调用已达本地上限: " + limit);
        this.limit = limit;
    }

    /**
     * 该成员当时的上限。
     *
     * @return 上限
     */
    public int limit() {
        return limit;
    }

    /**
     * 判定异常链里是否含成员本地容量错误。
     *
     * @param error 异常
     * @return true 表示是成员本地容量问题（应换成员，不算上游失败）
     */
    public static boolean isMember(Throwable error) {
        for (int depth = 0; error != null && depth < 32; depth++, error = error.getCause()) {
            if (error instanceof MemberCapacityException) {
                return true;
            }
        }
        return false;
    }
}
