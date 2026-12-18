package com.chua.shield.support;

/**
 * 保护程序在启动、许可证校验或解密失败时抛出的异常。
 *
 * <p>该类型刻意留在根包并随运行时一起明文打包：引导阶段只能依赖 JDK 与少量明文类，
 * 否则会形成「解密器本身也被加密」的死锁。</p>
 */
public class ShieldException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ShieldException(String message) {
        super(message);
    }

    public ShieldException(String message, Throwable cause) {
        super(message, cause);
    }
}
