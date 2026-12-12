package com.chua.common.support.serialize;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link DeserializationPolicy} 门户测试：内置 denyList 策略的真实判定面。
 *
 * <p>门户入口 = {@code ServiceProvider.of(DeserializationPolicy.class).getExtension("denylist")}
 * （{@code @SpiDefault} 实现）；断言落在「高危 gadget 前缀拒绝 / 普通业务类放行 /
 * 空名放行」上。策略语义为前缀匹配，故用代表类而非穷举黑名单行本身。</p>
 */
class DeserializationPolicyTest {

    private static DeserializationPolicy policy() {
        DeserializationPolicy policy = ServiceProvider.of(DeserializationPolicy.class).getExtension("denylist");
        assertNotNull(policy, "denylist 策略必须已注册");
        return policy;
    }

    @Test
    void denylistIsRegisteredAsSoleDefault() {
        Set<String> names = ServiceProvider.of(DeserializationPolicy.class).getExtensions();
        assertEquals(Set.of("DENYLIST"), names, "注册表必须只有 DENYLIST，实际 " + names);
    }

    @Test
    void highRiskGadgetPrefixesAreRejected() {
        DeserializationPolicy policy = policy();
        String[] denied = {
                "com.sun.rowset.JdbcRowSetImpl",
                "sun.rmi.server.UnicastServerRef",
                "jdk.internal.org.objectweb.asm.ClassReader",
                "java.rmi.server.UnicastRemoteObject",
                "java.lang.invoke.SerializedLambda",
                "javax.naming.InitialContext",
                "javax.management.BadAttributeValueExpException",
                "javax.script.ScriptEngine",
                "org.apache.commons.collections.functors.InvokerTransformer",
                "org.apache.commons.collections4.functors.InvokerTransformer",
                "org.apache.commons.beanutils.BeanComparator",
                "org.springframework.beans.factory.config.PropertyPathFactoryBean",
                "org.codehaus.groovy.runtime.ConvertedClosure",
                "org.yaml.snakeyaml.Yaml",
                "com.alibaba.fastjson.JSON",
                "com.alibaba.fastjson2.JSONObject",
                "org.apache.dubbo.common.URL",
                "com.thoughtworks.xstream.XStream",
                "org.h2.jdbc.JdbcConnection",
        };
        for (String className : denied) {
            assertFalse(policy.allows(className), "高危前缀必须拒绝: " + className);
        }
    }

    @Test
    void ordinaryClassesAreAllowed() {
        DeserializationPolicy policy = policy();
        for (String className : new String[]{
                "java.util.HashMap", "java.lang.String", "com.chua.example.MyDto",
                "org.apache.commons.lang3.StringUtils"}) {
            assertTrue(policy.allows(className), "普通类必须放行: " + className);
        }
    }

    @Test
    void blankClassNameIsAllowed() {
        DeserializationPolicy policy = policy();
        assertTrue(policy.allows(null), "null 类名按不反对返回 true");
        assertTrue(policy.allows(""), "空类名按不反对返回 true");
    }
}
