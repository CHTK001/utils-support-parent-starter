package example.osgi.greeter;

/**
 * 示例 SPI 接口（宿主侧）：演示 bundle 与宿主之间的共享契约。
 *
 * <p>放在宿主 classpath，并经框架配置
 * {@code org.osgi.framework.system.packages.extra} 导出为系统包，
 * bundle 用 {@code Import-Package} 导入——双方共用同一个 Class 对象，
 * {@code ServiceProvider.of(Greeter.class)} 才能查到 bundle 的实现。</p>
 */
public interface Greeter {

    /**
     * 打招呼。
     *
     * @param name 对方名称
     * @return 招呼文本
     */
    String greet(String name);
}
