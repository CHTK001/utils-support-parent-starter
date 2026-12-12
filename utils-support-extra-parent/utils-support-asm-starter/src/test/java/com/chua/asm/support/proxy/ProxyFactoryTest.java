package com.chua.asm.support.proxy;

import com.chua.common.support.proxy.ProxyFactory;
import com.chua.common.support.proxy.intercept.MethodIntercept;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ProxyFactory} 门户测试：jdk（common 内置）与 asm/javassist（本模块）的注册与真实代理。
 *
 * <p>门户入口 = SPI 按名取实现后 {@code createProxy}，拦截器通过
 * {@link MethodIntercept#invoke(Object, Method, Object[], Object)} 委托到真实目标对象
 * （不 mock 代理框架本身）。断言落在业务结论上：注册表、三工厂可取、未知回 null、
 * JDK 接口代理的拦截链真实命中目标方法。</p>
 */
class ProxyFactoryTest {

    public interface Greeter {
        String greet(String name);
    }

    public static class GreeterImpl implements Greeter {
        @Override
        public String greet(String name) {
            return "hello " + name;
        }
    }

    @Test
    void threeFactoriesAreRegistered() {
        Set<String> names = ServiceProvider.of(ProxyFactory.class).getExtensions();
        assertTrue(names.contains("JDK"), "注册表必须含 JDK，实际 " + names);
        assertTrue(names.contains("ASM"), "注册表必须含 ASM，实际 " + names);
        assertTrue(names.contains("JAVASSIST"), "注册表必须含 JAVASSIST，实际 " + names);
        assertNotNull(ServiceProvider.of(ProxyFactory.class).getExtension("jdk"));
        assertNotNull(ServiceProvider.of(ProxyFactory.class).getExtension("asm"));
        assertNotNull(ServiceProvider.of(ProxyFactory.class).getExtension("javassist"));
        assertNull(ServiceProvider.of(ProxyFactory.class).getExtension("no-such-proxy"),
                "未知实现必须返回 null");
    }

    @Test
    void jdkProxyInterceptsAndDelegates() {
        ProxyFactory<Greeter> factory = ServiceProvider.of(ProxyFactory.class).getExtension("jdk");
        GreeterImpl target = new GreeterImpl();
        MethodIntercept<Greeter> intercept = (obj, method, callArgs, proxy) -> {
            Method real = GreeterImpl.class.getMethod(method.getName(), method.getParameterTypes());
            return real.invoke(target, callArgs);
        };
        Greeter proxy = factory.createProxy(Greeter.class, new Class<?>[0],
                Greeter.class.getClassLoader(), intercept);
        assertNotNull(proxy);
        assertTrue(proxy instanceof Greeter, "代理必须实现目标接口");
        assertEquals("hello world", proxy.greet("world"),
                "拦截链必须真实委托到目标实现并返回其结果");
    }
}
