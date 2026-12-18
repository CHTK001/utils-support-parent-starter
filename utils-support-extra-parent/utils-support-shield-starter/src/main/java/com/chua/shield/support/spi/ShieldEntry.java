package com.chua.shield.support.spi;

/**
 * 归档形态处理器要处理的逻辑条目：路径是「放进受保护 jar 后的类路径」，内容是该条目的原始字节。
 */
public record ShieldEntry(String name, byte[] content) {
}
