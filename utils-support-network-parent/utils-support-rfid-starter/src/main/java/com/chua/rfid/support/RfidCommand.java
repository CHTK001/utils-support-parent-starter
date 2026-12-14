package com.chua.rfid.support;

/**
 * RFID 命令枚举（门面与编解码的统一口径）。
 *
 * <p>命令码是协议常量（非业务魔法值）：具体数值由各频段编解码映射到厂商帧，
 * 本枚举只统一四种动作与文本协议的命令字。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
public enum RfidCommand {

    /**
     * 盘存。
     */
    INVENTORY("INV"),

    /**
     * 读用户区。
     */
    READ("READ"),

    /**
     * 写用户区。
     */
    WRITE("WR"),

    /**
     * 锁定。
     */
    LOCK("LOCK");

    /**
     * 文本协议命令字。
     */
    private final String textCommand;

    /**
     * 构造命令枚举。
     *
     * @param textCommand 文本协议命令字
     */
    RfidCommand(String textCommand) {
        this.textCommand = textCommand;
    }

    /**
     * 获取文本协议命令字。
     *
     * @return 命令字
     */
    public String getTextCommand() {
        return textCommand;
    }

    /**
     * 按名称解析命令（忽略大小写）。
     *
     * @param name 命令名，可为 null
     * @return 命令，未匹配返回 {@code null}
     */
    public static RfidCommand fromName(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        for (RfidCommand command : values()) {
            if (command.name().equalsIgnoreCase(trimmed)
                    || command.textCommand.equalsIgnoreCase(trimmed)) {
                return command;
            }
        }
        return null;
    }
}
