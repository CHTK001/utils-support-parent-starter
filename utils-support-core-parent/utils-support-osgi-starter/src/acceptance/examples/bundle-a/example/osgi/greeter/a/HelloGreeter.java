package example.osgi.greeter.a;

import com.chua.common.support.spi.annotations.Spi;
import example.osgi.greeter.Greeter;

/**
 * 示例实现（bundle 侧）：只有一个 {@code @Spi} 注解，别无其他代码。
 *
 * <p>无 Activator、无框架 API、无索引文件。bundle 启动后宿主自动扫描到本类，
 * 实例化并发布，消费方用 {@code ServiceProvider.of(Greeter.class).getExtension("hello")}
 * 即可取到本实例；bundle 停止/卸载时自动反注册。</p>
 */
@Spi("hello")
public class HelloGreeter implements Greeter {

    @Override
    public String greet(String name) {
        return "Hello, " + name + "!";
    }
}
