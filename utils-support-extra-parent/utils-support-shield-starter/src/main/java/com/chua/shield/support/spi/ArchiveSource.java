package com.chua.shield.support.spi;

import java.util.Set;
import java.util.jar.Manifest;

/**
 * 归档输入源抽象：统一 zip/jar/war 文件与解包目录，供归档处理器按内容自动识别框架。
 */
public interface ArchiveSource extends AutoCloseable {

    /** 输入文件名或目录名（诊断用）。 */
    String fileName();

    /** 是否为解包目录。 */
    boolean directory();

    /** 清单，可能为 null（例如目录输入没有 META-INF/MANIFEST.MF）。 */
    Manifest manifest();

    /** 全部非目录条目名（使用 {@code /} 分隔）。 */
    Set<String> entryNames();

    /** 读取条目字节；不存在返回 null。 */
    byte[] read(String name);

    @Override
    default void close() {
    }
}
