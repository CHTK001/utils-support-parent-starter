package com.chua.shield.support.spi;

import java.util.Set;
import java.util.jar.Manifest;
import java.util.zip.ZipFile;

/**
 * 归档形态 SPI：把不同框架的可执行包（普通 jar、Spring Boot fat jar 等）展开成统一的逻辑条目视图。
 *
 * <p>实现通过 {@code @Spi} + {@code META-INF/extensions/com.chua.shield.support.spi.ShieldArchiveHandler}
 * 登记；打包时按 order 降序取第一个 {@link #supports} 为真的实现，因此新增一种框架只需新增一个实现并登记索引，
 * 打包主流程不用改。</p>
 */
public interface ShieldArchiveHandler {

    /** SPI 名，如 {@code jar}、{@code spring-boot}。 */
    String name();

    /** 优先级，越大越先被匹配（例如 Spring Boot 要排在普通 jar 前面）。 */
    default int order() {
        return 0;
    }

    /**
     * 是否处理该归档。
     *
     * @param manifest   输入 jar 的清单，可能为 null
     * @param entryNames 输入 jar 全部条目名
     */
    boolean supports(Manifest manifest, Set<String> entryNames);

    /**
     * 展开归档。实现不得修改归档内容，只读取条目字节并返回逻辑视图。
     */
    ArchivePlan plan(ZipFile archive, Manifest manifest);
}
