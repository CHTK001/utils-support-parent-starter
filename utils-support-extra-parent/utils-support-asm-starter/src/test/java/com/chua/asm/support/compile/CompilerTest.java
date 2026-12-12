package com.chua.asm.support.compile;

import com.chua.common.support.lang.compile.Compiler;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Compiler} 门户测试：asm 实现的真实源码编译与加载。
 *
 * <p>门户入口 = SPI 按名取 {@code asm} 实现后 {@code compiler(code)}。
 * 断言落在业务结论上：注册表、简单类源码编译后可实例化并调用方法返回预期值、
 * 不完整源码显式抛错（不得静默返回错误类）。</p>
 *
 * <p>注：Groovy 实现（groovy-starter）不在本模块类路径，真实编译口径由
 * groovy-starter 的脚本门户覆盖，本类只测 asm 实现。</p>
 */
class CompilerTest {

    @Test
    void asmCompilerIsRegistered() {
        Set<String> names = ServiceProvider.of(Compiler.class).getExtensions();
        assertTrue(names.contains("ASM"), "注册表必须含 ASM，实际 " + names);
        Compiler compiler = ServiceProvider.of(Compiler.class).getExtension("asm");
        assertNotNull(compiler);
        assertEquals(AsmCompiler.class, compiler.getClass());
    }

    @Test
    void compilesAndLoadsSimpleClass() throws Exception {
        Compiler compiler = ServiceProvider.of(Compiler.class).getExtension("asm");
        assertNotNull(compiler);
        String code = "package probe.gen; public class Hello { public String greet() { return \"hi\"; } }";
        Class<?> clazz = compiler.compiler(code);
        assertEquals("probe.gen.Hello", clazz.getName(), "编译产物类名必须与源码包名+类名一致");
        Object instance = clazz.getDeclaredConstructor().newInstance();
        assertEquals("hi", clazz.getMethod("greet").invoke(instance),
                "编译产物的方法必须真实可调用并返回源码中的值");
    }

    @Test
    void incompleteSourceIsRejected() {
        Compiler compiler = ServiceProvider.of(Compiler.class).getExtension("asm");
        assertNotNull(compiler);
        assertThrows(IllegalStateException.class,
                () -> compiler.compiler("package probe.gen; public class Broken {"),
                "不完整源码（缺右括号）必须显式拒绝，不得返回残缺类");
    }
}
