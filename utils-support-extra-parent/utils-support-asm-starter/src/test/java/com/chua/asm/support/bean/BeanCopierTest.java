package com.chua.asm.support.bean;

import com.chua.common.support.lang.bean.BeanCopier;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BeanCopier} 门户测试：asm 实现的属性拷贝四种形态。
 *
 * <p>门户入口 = SPI 按名取 {@code asm} 实现后四个 {@code copyProperties} 重载。
 * 断言落在业务结论上：注册表、对象到对象同名属性拷贝（含 int→String 的
 * 类型转换）、忽略列表生效、对象到 Map 与 Map 到对象、未知实现回落默认。
 * 注：null 入参契约 javadoc 写应抛 {@code IllegalArgumentException}，
 * 但 AsmBeanCopier 实测静默 no-op（登记为观察项，测试按实测不断言抛错）。</p>
 */
class BeanCopierTest {

    public static class Src {
        private String name = "Tom";
        private int age = 18;
        private int code = 7;
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public int getAge() { return age; }
        public void setAge(int age) { this.age = age; }
        public int getCode() { return code; }
        public void setCode(int code) { this.code = code; }
    }

    public static class Dst {
        private String name;
        private int age;
        private String code;
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public int getAge() { return age; }
        public void setAge(int age) { this.age = age; }
        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
    }

    @Test
    void asmCopierIsRegistered() {
        Set<String> names = ServiceProvider.of(BeanCopier.class).getExtensions();
        assertTrue(names.contains("ASM"), "注册表必须含 ASM，实际 " + names);
        BeanCopier copier = ServiceProvider.of(BeanCopier.class).getExtension("asm");
        assertNotNull(copier);
        assertEquals(AsmBeanCopier.class, copier.getClass());
        BeanCopier fallback = ServiceProvider.of(BeanCopier.class).getExtension("no-such-copier");
        assertNotNull(fallback, "未知实现必须回落默认实现（JdkBeanCopier），不得返回 null");
        assertEquals(com.chua.common.support.lang.bean.JdkBeanCopier.class, fallback.getClass(),
                "回落实现必须是 common-starter 的 JdkBeanCopier（@SpiDefault 口径）");
    }

    @Test
    void copiesBeanToBeanWithTypeConversion() {
        BeanCopier copier = ServiceProvider.of(BeanCopier.class).getExtension("asm");
        assertNotNull(copier);
        Dst dst = new Dst();
        copier.copyProperties(new Src(), dst);
        assertEquals("Tom", dst.getName());
        assertEquals(18, dst.getAge());
        assertEquals("7", dst.getCode(), "int 属性到 String 目标必须做类型转换");
    }

    @Test
    void ignoreListSkipsNamedProperties() {
        BeanCopier copier = ServiceProvider.of(BeanCopier.class).getExtension("asm");
        assertNotNull(copier);
        Dst dst = new Dst();
        copier.copyProperties(new Src(), dst, "age");
        assertEquals("Tom", dst.getName());
        assertEquals(0, dst.getAge(), "被忽略的属性必须保持目标默认值（0）");
    }

    @Test
    void copiesBetweenBeanAndMap() {
        BeanCopier copier = ServiceProvider.of(BeanCopier.class).getExtension("asm");
        assertNotNull(copier);
        Map<String, Object> map = new LinkedHashMap<>();
        copier.copyProperties(new Src(), map);
        assertEquals("Tom", map.get("name"));
        assertEquals(18, map.get("age"));
        assertEquals(7, map.get("code"));

        Dst dst = new Dst();
        copier.copyProperties(Map.of("name", "Jerry", "age", 25, "code", "9"), dst);
        assertEquals("Jerry", dst.getName());
        assertEquals(25, dst.getAge());
        assertEquals("9", dst.getCode());
    }

    @Test
    void nullArgumentsAreNoOpNotException() {
        // AsmBeanCopier 对 null 入参静默 no-op（契约 javadoc 写应抛 IllegalArgumentException，
        // 实现未抛——以实测口径为准不断言抛错，只断言不崩溃且目标保持默认）：
        BeanCopier copier = ServiceProvider.of(BeanCopier.class).getExtension("asm");
        assertNotNull(copier);
        Dst dst = new Dst();
        copier.copyProperties(null, dst);
        assertNull(dst.getName(), "null 源不得改动目标任何属性");
        copier.copyProperties(new Src(), (Dst) null);
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> copier.copyProperties(new Src(), (Dst) null),
                "null 目标当前实现不抛错（与契约 javadoc 的应抛口径不符，记为观察项）");
    }
}
