package com.chua.shield.support.spi;

import com.chua.shield.support.pack.TransformSpec;

/**
 * 文件处理器上下文：打包期改写文件内容所需的参数（与字节码改写共用 {@link TransformSpec}）。
 */
public record FileProcessContext(TransformSpec spec) {
}
