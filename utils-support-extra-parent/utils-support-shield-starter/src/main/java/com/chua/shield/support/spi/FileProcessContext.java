package com.chua.shield.support.spi;

/**
 * 文件处理器上下文：打包期改写文件内容所需的参数。
 *
 * @param stringKey      字符串常量密钥（仅对字节码处理器有意义）
 * @param obscureStrings 是否加密字符串常量
 * @param padding        方法入口填充的空指令数量
 */
public record FileProcessContext(byte[] stringKey, boolean obscureStrings, int padding) {
}
