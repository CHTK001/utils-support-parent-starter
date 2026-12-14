package com.chua.common.support.lang.placeholder;

import com.chua.common.support.objects.DefaultObjectContext;
import com.chua.common.support.objects.ObjectContext;
import com.chua.common.support.objects.environment.DefaultEnvironment;
import com.chua.common.support.objects.environment.Environment;
import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * {@link EnvironmentPlaceholderResolver} 门户测试。
 *
 * <p>门户入口 = SPI 按名取 {@code environment} 实现、直接 {@code new} 绑环境、
 * {@link Environment} 默认方法与 {@link ObjectContext} 默认方法四条路径；
 * 环境为真实 {@link DefaultEnvironment}，断言落在业务结论上：
 * 环境值优先于默认值、缺失回落默认值并转换、函数/三元/数组求值、
 * 整段文本多占位、{@code #{...}} 经表达式链、null 归一、注册表只含预期别名。
 * 独立使用路径不依赖 Spring（本类路径未装配 spring-starter）。</p>
 */
class EnvironmentPlaceholderPortalTest {

    private static Environment env() {
        return new DefaultEnvironment(Map.of(
                "server.port", "9090",
                "app.name", "demo",
                "feature.on", "true",
                "ratio", "0.5",
                "items", "[a,b,c]",
                "props", "{k1:v1,k2:v2}"));
    }

    private static EnvironmentPlaceholderResolver portal(Environment environment) {
        return new EnvironmentPlaceholderResolver(environment);
    }

    @Test
    void spiRegistrationExposesEnvironmentAndSystem() {
        Set<String> names = ServiceProvider.of(PlaceholderResolver.class).getExtensions();
        assertTrue(names.contains("ENVIRONMENT"), "注册表必须含 ENVIRONMENT，实际 " + names);
        assertTrue(names.contains("SYSTEM"), "注册表必须含 SYSTEM，实际 " + names);
        PlaceholderResolver resolver = ServiceProvider.of(PlaceholderResolver.class).getExtension("environment");
        assertNotNull(resolver, "environment 门户必须可经 SPI 取到");
        assertTrue(resolver instanceof EnvironmentPlaceholderResolver);
        assertNotNull(ServiceProvider.of(PlaceholderResolver.class).getExtension("system"),
                "system 解析器必须可经 SPI 取到（同包扫描或索引）");
    }

    @Test
    void environmentValueWinsAndDefaultFallsBackWithConversion() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertEquals("9090", resolver.resolvePlaceholder("${server.port:8080}"),
                "环境已有值必须优先于默认值");
        assertEquals("8080", resolver.resolvePlaceholder("${missing.port:8080}"),
                "缺失时默认值必须回落");
        assertEquals(Integer.valueOf(9090), resolver.resolve("${server.port:8080}", Integer.class));
        assertEquals(Integer.valueOf(8080), resolver.resolve("${missing.port:8080}", Integer.class),
                "缺失默认值必须按目标类型转换");
        assertEquals("demo", resolver.resolvePlaceholder("app.name"), "裸键名必须直查环境");
        assertEquals("9090", resolver.getProperty("server.port"), "getProperty 走环境直查");
    }

    @Test
    void functionsTernaryAndArrayAccessResolve() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertEquals("DEMO", resolver.resolvePlaceholder("${upper(demo)}"), "函数 upper 必须可用");
        assertEquals("demo", resolver.resolvePlaceholder("${lower(DEMO)}"), "函数 lower 必须可用");
        assertEquals("success", resolver.resolvePlaceholder("${feature.on ? 'success' : 'failed'}"),
                "三元条件走环境变量时必须判真（变量名经环境直查）");
        assertEquals("b", resolver.resolvePlaceholder("items[1]"), "数组下标必须取值");
        assertEquals("v2", resolver.resolvePlaceholder("props[k2]"), "Map 字段必须取值");
        String len = resolver.resolvePlaceholder("${length(demo)}");
        assertEquals("4", len, "函数 length 必须返回文本长度");
        assertEquals(Integer.valueOf(4), resolver.resolve("${length(demo)}", Integer.class),
                "函数结果必须可按目标类型转换");
    }

    @Test
    void textResolutionCoversMultiplePlaceholders() {
        String resolved = portal(env()).resolveText("port=${server.port:8080},name=${app.name},missing=${nope:fb}");
        assertEquals("port=9090,name=demo,missing=fb", resolved,
                "整段文本必须逐个展开且各用默认值口径");
    }

    @Test
    void spelExpressionGoesThroughExpressionChain() {
        // 无 Spring 时经默认表达式实现：未知变量回落内层文本（不得伪造求值、不得抛异常）
        String value = portal(env()).resolvePlaceholder("#{app.name}");
        assertEquals("app.name", value,
                "#{app.name} 无变量时默认链必须回落内层文本，实际 " + value);
    }

    @Test
    void environmentAndObjectContextDefaultMethodsReachSamePortal() {
        Environment environment = env();
        assertEquals("9090", environment.resolvePlaceholder("${server.port:8080}"),
                "Environment 默认方法必须直达门户");
        assertEquals("port=9090", environment.resolvePlaceholders("port=${server.port}"));

        ObjectContext context = new DefaultObjectContext();
        context.getEnvironment().setProperty("server.port", "9090");
        assertEquals("9090", context.resolvePlaceholder("${server.port:8080}"),
                "ObjectContext 默认方法必须经其 Environment 直达门户");
        assertEquals("name=demo", context.resolvePlaceholders("name=${app.name:demo}"));
    }

    @Test
    void nestedDefaultAndChainedValuesResolve() {
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("app.name", "demo");
        props.put("greeting", "hello-${app.name}");
        props.put("outer", "${inner}");
        props.put("inner", "deep");
        Environment env = new DefaultEnvironment(props);
        EnvironmentPlaceholderResolver resolver = portal(env);
        // 嵌套默认值：外层键缺失时默认值本身含占位符，须递归展开到环境真值
        String nested = resolver.resolveText("val=${missing:${app.name}}");
        assertEquals("val=demo", nested, "嵌套默认值的占位符必须递归解析到环境值");
        // 值链：手动属性值含占位符——DefaultEnvironment 只展开配置源值、不展开手动属性，
        // 裸键直查须经门户 expandValue 递归展开（收口缺口：此前返回原文 hello-${app.name}）
        assertEquals("hello-demo", resolver.resolvePlaceholder("greeting"),
                "手动属性值中的占位符须经门户递归展开，不得返回原文残片");
        assertEquals("deep", resolver.resolvePlaceholder("outer"),
                "两级值链必须展开到最终值");
    }

    @Test
    void circularReferenceFailsLoudlyNotSilently() {
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("a", "${b}");
        props.put("b", "${a}");
        EnvironmentPlaceholderResolver resolver = portal(new DefaultEnvironment(props));
        try {
            resolver.resolveText("x=${a}");
            fail("循环引用必须抛 IllegalArgumentException（StringValuePropertyResolver 循环检测），不得静默返回");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage() != null && expected.getMessage().contains("Circular"),
                    "循环引用异常文案必须指出 Circular，实际: " + expected.getMessage());
        }
    }

    @Test
    void textBoundariesAndUnresolvableHandling() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertEquals("plain-text", resolver.resolveText("plain-text"), "无占位符文本必须原样返回");
        assertEquals("", resolver.resolveText(""), "空文本必须原样返回");
        // 整段文本中未闭合的 ${ 不得被误判为占位符（StringValuePropertyResolver 走直通）
        assertEquals("a=${unclosed", resolver.resolveText("a=${unclosed"),
                "未闭合占位符文本必须原样返回（findPlaceholderEndIndex 回 -1 直通）");
        // 含 #{...} 的整段文本：门户 resolveText 只展开 ${}，#{...} 保持原样（仅整串入口求值）
        String mixed = resolver.resolveText("name=${app.name},expr=#{1+1}");
        assertEquals("name=demo,expr=#{1+1}", mixed,
                "整段文本中 #{...} 不展开（仅整串表达式入口走表达式链），${} 必须展开");
        // 未解析占位符在文本路径须响亮失败（默认 ignoreUnresolvable=false），不得静默变空串掩盖配置错误
        assertThrows(IllegalArgumentException.class,
                () -> resolver.resolveText("x=${totally.missing.key}"),
                "文本中无默认值且缺失的占位符必须抛 IllegalArgumentException");
    }

    @Test
    void typeConversionFallbackAndCustomFunction() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertEquals(Double.valueOf(0.5), resolver.resolve("${ratio:1.5}", Double.class));
        assertEquals(Boolean.TRUE, resolver.resolve("${feature.on:false}", Boolean.class));
        // 不可转换目标类型：Converter 回 null（既有契约），不得伪造对象
        assertNull(resolver.resolve("${server.port:8080}", UUID.class),
                "不可转换类型必须回 null（Converter.convertIfNecessary 契约）");
        assertNull(resolver.resolve("${missing}", Integer.class),
                "无默认值且缺失、按类型取必须回 null");
        assertNull(resolver.resolve("${server.port}", null), "null 目标类型必须回 null");
        // 自定义函数经 getSupport 注册后须在单表达式与整段文本两条路径都生效
        resolver.getSupport().registerFunction("rev", s -> new StringBuilder(s).reverse().toString());
        assertEquals("fedcba", resolver.resolvePlaceholder("${rev(abcdef)}"),
                "自定义函数在单表达式路径必须生效");
        assertEquals("x=fedcba", resolver.resolveText("x=${rev(abcdef)}"),
                "自定义函数在整段文本路径必须生效（单占位回本门户 step2，函数表同源）");
    }

    @Test
    void concurrentReuseIsStable() throws Exception {
        EnvironmentPlaceholderResolver resolver = portal(env());
        int threads = 8;
        int rounds = 50;
        ExecutorService pool = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>());
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.List<Future<?>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < rounds; i++) {
                        String v = resolver.resolvePlaceholder("${server.port:8080}");
                        if (!"9090".equals(v)) {
                            throw new AssertionError("并发解析漂移: " + v);
                        }
                        String text = resolver.resolveText("p=${server.port:8080},n=${app.name}");
                        if (!"p=9090,n=demo".equals(text)) {
                            throw new AssertionError("并发文本解析漂移: " + text);
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void builtInRandomTimeFunctionsHaveAssertableShape() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        // random(1)：上界 1 时 nextInt(1) 恒为 0，可断言（不依赖种子）
        assertEquals("0", resolver.resolvePlaceholder("${random(1)}"),
                "random(1) 必须恒为 0（上界语义可断言）");
        String rnd = resolver.resolvePlaceholder("${random(100)}");
        int parsed = Integer.parseInt(rnd);
        assertTrue(parsed >= 0 && parsed < 100, "random(100) 必须落在 [0,100)，实际 " + rnd);
        // uuid 形状：标准 UUID 文本（8-4-4-4-12 十六进制）
        String uuid = resolver.resolvePlaceholder("${uuid()}");
        assertTrue(uuid != null && uuid.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
                "uuid() 必须产出标准 UUID 形状，实际 " + uuid);
        // now(yyyy)：四位年份数字（当日年份，形状断言不硬编码年份数值）
        String year = resolver.resolvePlaceholder("${now(yyyy)}");
        assertTrue(year != null && year.matches("\\d{4}"), "now(yyyy) 必须为四位年份，实际 " + year);
        // 函数开关关闭：getSupport().functionDisable() 后单表达式与文本两路同口径失效
        resolver.getSupport().functionDisable();
        assertNull(resolver.resolvePlaceholder("${upper(demo)}"),
                "函数禁用后 ${upper(...)} 不得求值（回落裸键直查无此键）");
    }

    @Test
    void wholeStringValueSeparatorAndIgnoreUnresolvableAreAudited() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        // 整串精确断言（白名单）：含表达式文本只展开 ${}，#{...} 原样保留
        assertEquals("port=9090,name=demo,expr=#{1+1},tail=end",
                resolver.resolveText("port=${server.port:8080},name=${app.name},expr=#{1+1},tail=end"),
                "整串白名单：${} 展开、#{...} 原样、尾文本保留，逐字相等");
        // ignoreUnresolvable 透传：开启后文本中未解析占位符保留原样而不是抛异常
        resolver.getSupport().ignoreUnresolvable();
        assertEquals("x=${totally.missing.key},y=demo",
                resolver.resolveText("x=${totally.missing.key},y=${app.name}"),
                "ignoreUnresolvable 开启后未解析占位符必须保留原样、已解析照常展开");
        // 默认值分隔符为冒号：含冒号的默认值整段保留（jdbc url 场景）
        EnvironmentPlaceholderResolver fresh = portal(env());
        assertEquals("jdbc:mysql://127.0.0.1:3306/db",
                fresh.resolvePlaceholder("${db.url:jdbc:mysql://127.0.0.1:3306/db}"),
                "默认值含冒号时首个冒号后整段即默认值，不得截断");
    }

    @Test
    void textAndSingleExpressionParityForFunctionsAndManualValues() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        // 函数在文本中必须与单表达式同口径（upper/length 已锁，补 random/now 文本路径）
        assertEquals("0", resolver.resolveText("r=${random(1)}").substring(2),
                "random(1) 在文本路径必须恒为 0");
        // 三元在文本中：条件变量经环境直查判真
        assertEquals("v=success", resolver.resolveText("v=${feature.on ? 'success' : 'failed'}"),
                "三元在文本路径必须与单表达式同口径");
        // 数组/映射在文本中
        assertEquals("i=b", resolver.resolveText("i=${items[1]}"), "数组下标在文本路径必须取值");
        assertEquals("v=v2", resolver.resolveText("v=${props[k2]}"), "映射字段在文本路径必须取值");
        // 手动属性值含占位符：文本路径经 SVPR 递归展开（parseStringValue 对值再解析）
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("app.name", "demo");
        props.put("greeting", "hello-${app.name}");
        EnvironmentPlaceholderResolver chained = portal(new DefaultEnvironment(props));
        assertEquals("g=hello-demo", chained.resolveText("g=${greeting}"),
                "文本中命中手动属性值须递归展开占位符（与裸键 expandValue 同结论）");
        assertEquals("hello-demo", chained.resolvePlaceholder("greeting"),
                "裸键手动属性值须展开（前轮已锁，此处与文本路径对齐）");
    }

    @Test
    void customPrefixAndValueFunctionAndSingleUnresolvableParity() {
        // 值内函数：手动属性值含 ${upper(...)}，单表达式与文本两路须同结论（expandValue/SVPR 值递归）
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("app.name", "demo");
        props.put("shout", "${upper(${app.name})}");
        EnvironmentPlaceholderResolver chained = portal(new DefaultEnvironment(props));
        assertEquals("DEMO", chained.resolvePlaceholder("shout"),
                "裸键值内函数须在单表达式路径求值（expandValue→resolveText→resolveSingleInText）");
        assertEquals("s=DEMO", chained.resolveText("s=${shout}"),
                "值内函数须在文本路径求值（SVPR 对替换值递归）");

        // 自定义前缀：单表达式入口剥前缀须认 support 配置（此前硬编码 ${ }）
        EnvironmentPlaceholderResolver custom = portal(env());
        custom.getSupport().setPlaceholderPrefix("${");
        custom.getSupport().setPlaceholderSuffix("}");
        assertEquals("9090", custom.resolvePlaceholder("${server.port:8080}"),
                "默认前缀单表达式保持不变（回归锚）");
        // 非默认前缀（如 #{...} 风格用 ${} 之外）：resolvePlaceholder 与 resolveText 同口径
        EnvironmentPlaceholderResolver bracket = portal(env());
        bracket.getSupport().setPlaceholderPrefix("[[");
        bracket.getSupport().setPlaceholderSuffix("]]");
        assertEquals("9090", bracket.resolvePlaceholder("[[server.port:8080]]"),
                "自定义前后缀单表达式须剥自定义包裹求值");
        assertEquals("p=9090", bracket.resolveText("p=[[server.port:8080]]"),
                "自定义前后缀文本须展开（carrier 透传已锁，此处与单表达式对齐）");

        // 未解析三路口径：单表达式回 null、文本默认抛异常、忽略开启后保留原样
        EnvironmentPlaceholderResolver fresh = portal(env());
        assertNull(fresh.resolvePlaceholder("${totally.missing.key}"),
                "单表达式未解析回 null（契约）");
        assertThrows(IllegalArgumentException.class,
                () -> fresh.resolveText("x=${totally.missing.key}"),
                "文本默认未解析抛异常（SVPR 口径）");
        fresh.getSupport().ignoreUnresolvable();
        assertEquals("x=${totally.missing.key}", fresh.resolveText("x=${totally.missing.key}"),
                "文本忽略开启后保留原样（已锁）");
        assertNull(fresh.resolvePlaceholder("${totally.missing.key}"),
                "忽略配置只影响文本扫描，不得改变单表达式回 null 契约");
    }

    @Test
    void customPrefixManualValueExpansionAndTextHashBoundary() {
        // 自定义前后缀下手动属性值含自定义占位符：单表达式与文本须同结论（expandValue 前缀感知）
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("app.name", "demo");
        props.put("greeting", "hello-[[app.name]]");
        EnvironmentPlaceholderResolver bracket = portal(new DefaultEnvironment(props));
        bracket.getSupport().setPlaceholderPrefix("[[");
        bracket.getSupport().setPlaceholderSuffix("]]");
        assertEquals("hello-demo", bracket.resolvePlaceholder("greeting"),
                "自定义前缀下手动属性值须递归展开（expandValue 前缀感知）");
        assertEquals("g=hello-demo", bracket.resolveText("g=[[greeting]]"),
                "自定义前缀文本须展开手动值内占位符（SVPR 值递归同口径）");
        // 默认前缀回归锚：手动值含 ${} 仍展开
        Map<String, Object> props2 = new java.util.HashMap<>();
        props2.put("app.name", "demo");
        props2.put("greeting", "hello-${app.name}");
        assertEquals("hello-demo", portal(new DefaultEnvironment(props2)).resolvePlaceholder("greeting"),
                "默认前缀手动值展开保持不变");
        // 文本路径 #{...} 边界：含未闭合 #{ 的文本不得被误当表达式拆分（SVPR 只认 ${ 前缀，直通）
        EnvironmentPlaceholderResolver fresh = portal(env());
        assertEquals("a=#{unclosed", fresh.resolveText("a=#{unclosed"),
                "文本中未闭合 #{ 必须原样保留（不展开、不得抛）");
        assertEquals("a=demo,b=#{1+1}", fresh.resolveText("a=${app.name},b=#{1+1}"),
                "文本混排：${} 展开、#{} 原样（仅整串入口求值）");
    }

    @Test
    void emptyPrefixGuardAndValueTernaryParity() {
        // 空前缀守卫：support 前缀被清空时 expandValue 不得进循环（空串 contains 恒真）
        // 且单表达式剥包裹的长度守卫不得越界；两路须回直查结论而非挂起/抛错
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("greeting", "hello");
        props.put("app.name", "demo");
        EnvironmentPlaceholderResolver emptyPrefix = portal(new DefaultEnvironment(props));
        emptyPrefix.getSupport().setPlaceholderPrefix("");
        assertEquals("hello", emptyPrefix.resolvePlaceholder("greeting"),
                "空前缀下裸键须直查返回（expandValue 空前缀守卫）");
        assertEquals("hello", emptyPrefix.resolvePlaceholder("${greeting}"),
                "空前缀下 ${} 包裹在步2不剥（长度守卫），步3/4 仍须命中环境值");
        // 值内三元：手动属性值含三元表达式，两路同结论
        Map<String, Object> props2 = new java.util.HashMap<>();
        props2.put("feature.on", "true");
        props2.put("status", "${feature.on ? 'success' : 'failed'}");
        EnvironmentPlaceholderResolver chained = portal(new DefaultEnvironment(props2));
        assertEquals("success", chained.resolvePlaceholder("status"),
                "值内三元在单表达式路径须求值（expandValue→文本→resolveSingleInText）");
        assertEquals("s=success", chained.resolveText("s=${status}"),
                "值内三元在文本路径须求值（SVPR 值递归）");
        // 自定义前缀文本中含 #{}：仍原样保留（文本不展开 #{} 的口径不受前缀配置影响）
        EnvironmentPlaceholderResolver bracket = portal(env());
        bracket.getSupport().setPlaceholderPrefix("[[");
        bracket.getSupport().setPlaceholderSuffix("]]");
        assertEquals("p=9090,e=#{1+1}", bracket.resolveText("p=[[server.port:8080]],e=#{1+1}"),
                "自定义前缀文本：[[ ]] 展开、#{} 原样");
    }

    @Test
    void emptyAffixAndSelfReferenceConvergence() {
        // 空前后缀：support 前后缀同时清空时，单表达式须回落默认 ${ } 剥包裹才命中环境值；
        // 文本路径配置透传空前缀后 SVPR indexOf("") 恒 0，须与单表达式同收口（直查或直通不得挂起）
        Map<String, Object> props = new java.util.HashMap<>();
        props.put("app.name", "demo");
        props.put("greeting", "hello-${app.name}");
        EnvironmentPlaceholderResolver bare = portal(new DefaultEnvironment(props));
        bare.getSupport().setPlaceholderPrefix("");
        bare.getSupport().setPlaceholderSuffix("");
        assertEquals("hello-demo", bare.resolvePlaceholder("greeting"),
                "空前后缀下裸键手动值须仍展开 ${} 默认占位符（前缀回落默认）");
        assertEquals("hello-demo", bare.resolvePlaceholder("${greeting}"),
                "空前后缀下 ${} 包裹单表达式须命中（步2 回落默认剥包裹）");
        String text = bare.resolveText("g=${greeting}");
        assertTrue("g=hello-demo".equals(text) || "g=${greeting}".equals(text),
                "空前后缀文本须收敛为展开或直通原文，不得抛/挂起，实际: " + text);
        // 自引用字面量值：值恰为 ${self} 属环引用，SVPR 循环检测响亮抛 Circular（与 a↔b 环同口径，
        // 不得以同值收敛静默返回原文掩盖配置环）；此处只锁响亮失败，不断言收敛返回。
        Map<String, Object> selfProps = new java.util.HashMap<>();
        selfProps.put("self", "${self}");
        EnvironmentPlaceholderResolver selfRef = portal(new DefaultEnvironment(selfProps));
        IllegalArgumentException selfSingle = assertThrows(IllegalArgumentException.class,
                () -> selfRef.resolvePlaceholder("self"),
                "自引用单表达式须响亮抛环（不得以同值收敛静默返回）");
        assertTrue(selfSingle.getMessage() != null && selfSingle.getMessage().contains("Circular"),
                "自引用异常须指出 Circular，实际: " + selfSingle.getMessage());
        IllegalArgumentException selfTextEx = assertThrows(IllegalArgumentException.class,
                () -> selfRef.resolveText("x=${self}"),
                "自引用文本须响亮抛环（SVPR 递归值展开触发循环检测）");
        assertTrue(selfTextEx.getMessage() != null && selfTextEx.getMessage().contains("Circular"),
                "自引用文本异常须指出 Circular，实际: " + selfTextEx.getMessage());
    }

    @Test
    void nullInputsReturnNullAndMissingWithoutDefaultReturnsNull() {
        EnvironmentPlaceholderResolver resolver = portal(env());
        assertNull(resolver.resolvePlaceholder(null));
        assertNull(resolver.resolvePlaceholder("${missing}"), "无默认值且缺失必须返回 null");
        assertNull(resolver.resolve(null, String.class));
        assertNull(resolver.resolveText(null));
        assertNull(resolver.getProperty(null));
        assertThrows(IllegalArgumentException.class, () -> new EnvironmentPlaceholderResolver(null),
                "null 环境必须拒绝构造（不得静默回落系统属性）");
    }
}
