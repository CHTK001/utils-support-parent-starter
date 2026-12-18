package com.chua.shield.support.spi;

/**
 * 归档形态 SPI：按输入文件内容自动识别框架与布局（普通 jar、Spring Boot、Quarkus uber、Micronaut、
 * Vert.x、WAR、OSGi、解包目录等），并展开成统一的逻辑条目视图。
 *
 * <p>实现通过 {@code @Spi} + {@code META-INF/extensions/com.chua.shield.support.spi.ShieldArchiveHandler}
 * 登记；打包时按 order 降序取第一个 {@link #supports(ArchiveSource)} 为真的实现，因此新增一种框架
 * 只需新增实现并登记索引，打包主流程不用改。</p>
 */
public interface ShieldArchiveHandler {

    /** SPI 名，如 {@code jar}、{@code spring-boot}、{@code war}。 */
    String name();

    /** 优先级，越大越先被匹配（框架专用处理器排在通用 jar 前面）。 */
    default int order() {
        return 0;
    }

    /**
     * 根据输入文件内容（清单属性、条目布局、目录结构）判断是否由本处理器处理。
     */
    boolean supports(ArchiveSource source);

    /**
     * 展开归档。实现不得修改输入，只读取条目字节并返回逻辑视图；无主类时 realMain 可为空，
     * 由启动器以 {@code java -jar app-shield.jar <主类>} 方式运行。
     */
    ArchivePlan plan(ArchiveSource source);
}
