package com.chua.shield.support.spi;

import java.util.Set;

/**
 * 文件处理器 SPI：按文件后缀分派到具体实现，决定该文件是否加密以及加密前如何转换内容。
 *
 * <p>实现通过 {@code @Spi} + {@code META-INF/extensions/com.chua.shield.support.spi.ShieldFileProcessor}
 * 登记；{@code java} 负责字节码（字符串加密/指令填充），{@code yaml}/{@code properties}/{@code json}/
 * {@code xml}/{@code html}/{@code text}/{@code jar} 负责声明为敏感资源（整份加密进 {@code META-INF/shield/r/}），
 * {@code default} 作为未命中后缀的兜底。</p>
 */
public interface ShieldFileProcessor {

    /** SPI 名，如 {@code java}、{@code yaml}。 */
    String name();

    /** 命中的后缀（小写、带点），如 {@code .yml}；兜底实现返回空集合。 */
    Set<String> suffixes();

    /** 命中的条目是否必须加密（即使打包选项里未列出该后缀）。 */
    boolean sensitive();

    /**
     * 加密前的内容转换；不需要转换时原样返回。
     *
     * @param entryName 逻辑条目名（如 {@code demo/Hello.class}）
     * @param content   原始字节
     * @param context   打包参数
     */
    byte[] process(String entryName, byte[] content, FileProcessContext context);
}
