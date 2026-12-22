package com.chua.common.support.spi;

import com.chua.common.support.spi.annotations.Spi;
import com.chua.common.support.spi.definition.ServiceDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ServiceProvider 懒加载代理门户测试。
 *
 * <p>断言落在业务结论上：① getLazyExtension 取到即代理、首次调用才实例化并绑定；
 * ② getObjectProvider 按名称顺序从高优先级到低优先级尝试，首个成功即绑定，后续调用固定。</p>
 */
class ServiceProviderLazyProxyTest {

    public interface Greeter {
        String greet(String name);
    }

    @Spi(value = "lazy-a", order = 10)
    public static class LazyA implements Greeter {
        static final AtomicInteger created = new AtomicInteger();

        public LazyA() {
            created.incrementAndGet();
        }

        @Override
        public String greet(String name) {
            return "A:" + name;
        }
    }

    @Spi(value = "lazy-b", order = 5)
    public static class LazyB implements Greeter {
        static final AtomicInteger created = new AtomicInteger();

        public LazyB() {
            created.incrementAndGet();
        }

        @Override
        public String greet(String name) {
            return "B:" + name;
        }
    }

    @AfterEach
    void cleanup() {
        LazyA.created.set(0);
        LazyB.created.set(0);
    }

    /** 以 implClass 注册，令 getObj/newInstance 真正走构造器而非把 Class 对象当实例。 */
    private static void register(ServiceProvider<Greeter> provider, String name, Class<?> implClass, int order) {
        ServiceDefinition def = new ServiceDefinition();
        def.setName(name.toUpperCase());
        def.setImplClass(implClass);
        def.setType(Greeter.class);
        def.setOrder(order);
        provider.register(def);
    }

    @Test
    void lazyExtensionDefersInstantiationUntilFirstCall() {
        ServiceProvider<Greeter> provider = ServiceProvider.of(Greeter.class);
        register(provider, "lazy-a", LazyA.class, 10);
        try {
            Greeter proxy = provider.getLazyExtension("lazy-a");
            assertNotNull(proxy, "懒加载代理必须非 null");
            assertEquals(0, LazyA.created.get(), "取代理时不得实例化目标");
            assertEquals("A:x", proxy.greet("x"), "首次调用解析到目标");
            assertEquals(1, LazyA.created.get(), "首次调用恰好实例化一次");
            assertEquals("A:y", proxy.greet("y"), "后续调用沿用绑定实例");
            assertEquals(1, LazyA.created.get(), "后续调用不得重复实例化");
        } finally {
            provider.unregister("lazy-a", null);
        }
    }

    @Test
    void lazyExtensionThrowsOnCallWhenNameMissingAndNoDefault() {
        ServiceProvider<Greeter> provider = ServiceProvider.of(Greeter.class);
        register(provider, "lazy-b", LazyB.class, 5);
        try {
            Greeter proxy = provider.getLazyExtension("no-such-name");
            assertNotNull(proxy, "取代理仍应成功，错误推迟到调用期");
            IllegalStateException ex = assertThrows(IllegalStateException.class, () -> proxy.greet("z"),
                    "未知名且无默认实现，首次调用抛出可读错误");
            assertTrue(ex.getMessage().contains("no-such-name"));
        } finally {
            provider.unregister("lazy-b", null);
        }
    }

    @Test
    void objectProviderBindsFirstSuccessfulByNameOrder() {
        ServiceProvider<Greeter> provider = ServiceProvider.of(Greeter.class);
        register(provider, "lazy-a", LazyA.class, 10);
        register(provider, "lazy-b", LazyB.class, 5);
        try {
            // 名称顺序 a,b：第一个成功的 a 即绑定，后续调用不得漂移到 b
            Greeter proxy = provider.getObjectProvider("lazy-a,lazy-b");
            assertEquals("A:1", proxy.greet("1"));
            assertEquals("A:2", proxy.greet("2"));
            assertEquals(1, LazyA.created.get(), "首个名称绑定一次");
            assertEquals(0, LazyB.created.get(), "首个成功即绑定，不尝试后续名称");

            // 反向顺序：首个名称不存在时按序尝试下一个
            Greeter proxy2 = provider.getObjectProvider("no-such,lazy-b");
            assertEquals("B:3", proxy2.greet("3"));
            assertEquals(1, LazyB.created.get());
        } finally {
            provider.unregister("lazy-a", null);
            provider.unregister("lazy-b", null);
        }
    }
}
