package com.chua.rfid.support.model;

/**
 * 标签锁定范围（EPC Gen2 MemBank 口径，HF/LF 由编解码折算或明确拒绝）。
 *
 * <p>锁定动作不可逆：门面默认方法会先确认范围非空才下发。{@code OPEN} 表示不锁
 * （仅携带口令打开权限），其余为真实锁定动作。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum RfidLockScope {

    /**
     * 不锁定（仅打开权限）。
     */
    OPEN(0),

    /**
     * 锁 kill 口令（EPC Gen2：MemBank 0 的 kill 权限位）。
     */
    KILL_PASSWORD(1),

    /**
     * 锁访问口令（EPC Gen2：MemBank 0 的 access 权限位）。
     */
    ACCESS_PASSWORD(2),

    /**
     * 锁 EPC 存储区（EPC Gen2：MemBank 1）。
     */
    EPC_MEMORY(3),

    /**
     * 锁 TID 存储区（EPC Gen2：MemBank 2）。
     */
    TID_MEMORY(4),

    /**
     * 锁用户存储区（EPC Gen2：MemBank 3）。
     */
    USER_MEMORY(5);

    /**
     * 厂商动作码原值（由编解码解释）。
     */
    private final int actionCode;

    /**
     * 构造锁定范围。
     *
     * @param actionCode 动作码原值
     */
    RfidLockScope(int actionCode) {
        this.actionCode = actionCode;
    }

    /**
     * 获取动作码原值。
     *
     * @return 动作码
     */
    public int getActionCode() {
        return actionCode;
    }

    /**
     * 是否为真实锁定动作（非 {@link #OPEN}）。
     *
     * @return 是返回 {@code true}
     */
    public boolean isLocking() {
        return this != OPEN;
    }

    /**
     * 按名称解析锁定范围（忽略大小写）。
     *
     * @param name 名称，可为 null
     * @return 锁定范围，未匹配返回 {@link #OPEN}
     */
    public static RfidLockScope fromName(String name) {
        if (name == null) {
            return OPEN;
        }
        String trimmed = name.trim();
        for (RfidLockScope scope : values()) {
            if (scope.name().equalsIgnoreCase(trimmed)) {
                return scope;
            }
        }
        return OPEN;
    }
}
