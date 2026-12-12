package com.chua.common.support.ai.rule;

import com.chua.common.support.spi.ServiceProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RuleBuilder} 门户测试：NATIVE 构造器经 {@link Rule} 工厂的真实构建与求值。
 *
 * <p>门户入口 = {@link Rule#builder()} / {@link Rule#definition(String)}（SPI 按
 * {@link RuleType} 装配，common 只注册 {@code native}）；断言落在「注册表、
 * 表达式构造期编译、单次构建约束、无 id 拒绝、matched 的 OR/恒真语义、
 * apply 按序写上下文、RuleSet 降序稳定排序与重复 id 拒绝」上。</p>
 */
class RuleBuilderTest {

    @Test
    void nativeBuilderIsTheOnlyRegistered() {
        Set<String> names = ServiceProvider.of(RuleBuilder.class).getExtensions();
        assertEquals(Set.of("NATIVE"), names, "本模块注册表必须只有 NATIVE，实际 " + names);
        RuleBuilder builder = Rule.builder();
        assertEquals(RuleType.NATIVE, builder.type());
        assertEquals(DefaultNativeRuleBuilder.class, builder.getClass());
        assertNull(ServiceProvider.of(RuleBuilder.class).getExtension("ai"),
                "AI 底座不在本模块 classpath，未知名必须返回 null");
        assertThrows(RuleException.class, () -> RuleType.AI.builder(),
                "AI 构造器缺失必须抛 RuleException 而不是返回 null");
    }

    @Test
    void expressionRuleMatchesAndAppliesInOrder() {
        Rule rule = Rule.definition("is-adult")
                .when("age >= 18")
                .then(ctx -> ctx.set("verdict", "成年"))
                .build();
        assertEquals("is-adult", rule.id());
        assertEquals("is-adult", rule.name(), "未覆盖显示名时 name 必须等于 id");
        assertEquals(RuleType.NATIVE, rule.type());
        assertEquals(0, rule.salience());
        assertEquals(RuleEffect.NONE, rule.effect());

        AiRuleContext adult = AiRuleContext.of(Map.of("age", 20));
        assertTrue(rule.matched(adult), "age=20 必须命中 age >= 18");
        rule.apply(adult);
        assertEquals("成年", adult.get("verdict"));

        AiRuleContext kid = AiRuleContext.of(Map.of("age", 10));
        assertEquals(false, rule.matched(kid), "age=10 不得命中");
    }

    @Test
    void unconditionalRuleAlwaysMatchesAndOrSemantics() {
        Rule always = Rule.definition("always").build();
        assertTrue(always.matched(AiRuleContext.of(Map.of())), "无 when 必须视为恒真");

        Rule either = Rule.definition("either")
                .when("age >= 18")
                .when("vip == true")
                .build();
        assertTrue(either.matched(AiRuleContext.of(Map.of("vip", true))),
                "OR 语义：第二个条件命中即成立");
        assertEquals(false, either.matched(AiRuleContext.of(Map.of("age", 3, "vip", false))),
                "两个条件都不命中必须不成立");
    }

    @Test
    void builderIsSingleUseAndRequiresId() {
        assertThrows(IllegalArgumentException.class, () -> Rule.builder().id("  "),
                "空白 id 必须拒绝");
        assertThrows(RuleException.class, () -> Rule.builder().build(),
                "无 id 构建必须拒绝");
        assertThrows(RuleException.class, () -> Rule.builder().id("a").id("b"),
                "已指定不同标识后改 id 必须拒绝");
        RuleBuilder built = Rule.definition("once");
        built.build();
        assertThrows(RuleException.class, built::build, "build 成功后再次 build 必须拒绝");
        assertThrows(RuleException.class, () -> built.when("age > 1"),
                "build 成功后继续写条件必须拒绝");
    }

    @Test
    void badExpressionFailsAtConstructionTime() {
        assertThrows(RuleException.class, () -> Rule.definition("bad").when("age >>"),
                "语法错误必须在构造期抛 RuleException，不得留到执行期");
        assertThrows(NullPointerException.class,
                () -> Rule.definition("np").when((java.util.function.Predicate<AiRuleContext>) null),
                "null 条件必须拒绝");
        assertThrows(RuleException.class, () -> Rule.definition("dt").to("a").to("b"),
                "重复指定 to 必须拒绝（至多一次）");
    }

    @Test
    void ruleSetSortsBySalienceDescAndRejectsDuplicates() {
        Rule low = Rule.definition("low").salience(1).build();
        Rule high = Rule.definition("high").salience(10).build();
        Rule mid = Rule.definition("mid").salience(5).build();
        RuleSet set = new RuleSet(List.of(low, high, mid));
        assertEquals(List.of("high", "mid", "low"),
                set.rules().stream().map(Rule::id).toList(),
                "RuleSet 必须按 salience 降序");
        assertEquals(RuleType.NATIVE, set.type());
        assertEquals(3, set.size());
        assertNotNull(set.byId("high"));
        assertNull(set.byId("missing"), "不存在的 id 必须返回 null");

        assertThrows(IllegalArgumentException.class,
                () -> new RuleSet(List.of(Rule.definition("dup").build(), Rule.definition("dup").build())),
                "重复 id 的规则集必须拒绝");
        assertThrows(IllegalArgumentException.class, () -> new RuleSet(List.of()),
                "空规则集必须拒绝");
    }
}
