package com.chua.common.support.objects.register;

import com.chua.common.support.network.server.annotations.RequestMethod;
import com.chua.common.support.objects.definition.BeanDefinition;
import com.chua.common.support.objects.definition.TypeBeanDefinition;
import com.chua.common.support.objects.register.impl.AnnotationBeanDefinitionRegister;
import com.chua.common.support.objects.register.impl.DefaultBeanDefinitionRegister;
import com.chua.common.support.objects.register.impl.SpiBeanDefinitionRegister;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BeanDefinitionRegister} 门户测试：三注册器（可写/注解/只读 SPI）的真实语义。
 *
 * <p>门户入口 = {@code ServiceProvider.of(BeanDefinitionRegister.class).getExtension(name)}；
 * 定义经 {@link TypeBeanDefinition#of(Class)} 构建。断言落在「注册表与优先级、
 * 可写注册器的注册/注销/按名/按类型/按注解检索、spi 只读抛错」上。
 * 注册器实例为 SPI 单例，用例间以 {@code unregister} 还原不污染后续。</p>
 */
class BeanDefinitionRegisterTest {

    @RequestMethod("/api")
    static class MarkedBean {
        @RequestMethod(value = "/ping")
        public String ping() {
            return "pong";
        }
    }

    static class PlainBean {
    }

    private static BeanDefinitionRegister register(String name) {
        BeanDefinitionRegister register = ServiceProvider.of(BeanDefinitionRegister.class).getExtension(name);
        assertNotNull(register, name + " 注册器必须已注册");
        return register;
    }

    @Test
    void threeRegistersAreRegisteredWithPriorities() {
        Set<String> names = ServiceProvider.of(BeanDefinitionRegister.class).getExtensions();
        assertEquals(Set.of("DEFAULT", "ANNOTATION", "SPI"), names,
                "注册表必须含三注册器，实际 " + names);
        assertEquals(DefaultBeanDefinitionRegister.class, register("default").getClass());
        assertEquals(AnnotationBeanDefinitionRegister.class, register("annotation").getClass());
        assertEquals(SpiBeanDefinitionRegister.class, register("spi").getClass());
        assertEquals("default", register("default").getName());
        assertEquals("annotation", register("annotation").getName());
        assertEquals("spi", register("spi").getName());
        assertEquals(0, register("default").getPriority());
        assertEquals(10, register("annotation").getPriority());
        assertEquals(20, register("spi").getPriority());
        assertNull(ServiceProvider.of(BeanDefinitionRegister.class).getExtension("no-such-register"),
                "未知注册器必须返回 null");
    }

    @Test
    void defaultRegisterRoundTripsDefinitions() {
        BeanDefinitionRegister register = register("default");
        BeanDefinition marked = TypeBeanDefinition.of(MarkedBean.class);
        BeanDefinition plain = TypeBeanDefinition.of(PlainBean.class);
        try {
            assertTrue(register.isSupport(marked), "default 注册器支持任意定义（恒 true）");
            assertTrue(register.register(marked), "注册带注解定义必须成功");
            assertTrue(register.register(plain), "注册普通定义必须成功");
            assertFalse(register.register(null), "null 定义必须被拒（返回 false）");

            assertTrue(register.containsBean(marked.getName()));
            assertEquals(marked, register.getBeanDefinition(marked.getName()));
            assertEquals(1, register.getBeanDefinitionOfType(MarkedBean.class.getName()).size(),
                    "按类型应恰命中 marked 定义");
            assertTrue(register.getBeansWithAnnotation(RequestMethod.class).containsKey(marked.getName()),
                    "按注解应能找到带 @RequestMethod 的定义");

            assertTrue(register.unregister(marked.getName()), "按名注销必须成功");
            assertFalse(register.containsBean(marked.getName()));
            assertNull(register.getBeanDefinition(marked.getName()));
        } finally {
            register.unregister(marked);
            register.unregister(plain);
        }
        assertFalse(register.containsBean(plain.getName()), "按定义注销后不得残留");
    }

    @Test
    void spiRegisterIsReadOnly() {
        BeanDefinitionRegister spi = register("spi");
        BeanDefinition marked = TypeBeanDefinition.of(MarkedBean.class);
        assertFalse(spi.isSupport(marked), "spi 注册器 isSupport 恒 false（只读索引）");
        assertFalse(spi.isWritable(), "spi 注册器必须声明不可写");
        assertThrows(UnsupportedOperationException.class, () -> spi.register(marked),
                "spi 注册器手动注册必须抛 UnsupportedOperationException");
        assertThrows(UnsupportedOperationException.class, () -> spi.unregister(marked),
                "spi 注册器按定义注销必须抛 UnsupportedOperationException");
        assertThrows(UnsupportedOperationException.class, () -> spi.unregister("anything"),
                "spi 注册器按名注销必须抛 UnsupportedOperationException");
    }

    @Test
    void annotationRegisterBehavesLikeWritableStore() {
        BeanDefinitionRegister register = register("annotation");
        BeanDefinition plain = TypeBeanDefinition.of(PlainBean.class);
        try {
            assertTrue(register.isSupport(plain));
            assertTrue(register.register(plain));
            assertTrue(register.containsBean(plain.getName()));
            assertEquals(plain, register.getBeanDefinition(plain.getName()));
        } finally {
            register.unregister(plain);
        }
        assertFalse(register.containsBean(plain.getName()));
    }
}
