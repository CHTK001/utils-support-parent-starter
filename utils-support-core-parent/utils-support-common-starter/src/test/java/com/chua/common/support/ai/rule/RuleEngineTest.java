package com.chua.common.support.ai.rule;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规则引擎门户测试：覆盖从 {@link Rule} 定义、{@link RuleSet} 装配到
 * {@link RuleExecutor} 求值、{@link RuleResult} 读取的完整公共入口。
 *
 * <p>门户口径（2026-12-09 定版）：调用方只通过 {@code Rule.definition/builder}、
 * {@code RuleSet.of}、{@code RuleExecutor.of}、{@code RuleResult} 使用规则引擎，
 * 因此断言全部落在这些门户入口上，不单独为 {@link NativeRule}、
 * {@link DefaultNativeRuleBuilder}、{@link RuleExpression} 等内部协作者建测试类。
 * 表达式能力经 {@code when(String)} 与 {@link RuleExpression#of(String)} 两个
 * 公共入口验证。</p>
 *
 * <p>覆盖：默认值、条件 OR 语义、表达式（路径/IN/LIKE/BETWEEN/IS NULL/缺失路径）、
 * 构造期报错、salience 稳定排序、执行顺序、HALT 中断、to 跳转与 effect 匹配、
 * 成环上限、未知跳转目标、变量注入时机、结果快照与最重档位聚合。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class RuleEngineTest {

    /**
     * 门户默认值：仅给标识即可构造规则，名称回落到标识，其余取默认；
     * 无条件视为恒真；未声明动作与变量。
     */
    @Test
    void definitionBuildsRuleWithContractDefaults() {
        Rule rule = Rule.definition("r1").build();

        assertEquals("r1", rule.id());
        assertEquals("r1", rule.name());
        assertEquals(RuleType.NATIVE, rule.type());
        assertNull(rule.description());
        assertNull(rule.message());
        assertNull(rule.target());
        assertEquals(0, rule.salience());
        assertEquals(RuleEffect.NONE, rule.effect());
        assertFalse(rule.hasActions());
        assertFalse(rule.hasVariables());
        assertTrue(rule.matched(AiRuleContext.of((Object) null)), "无条件规则恒真");
    }

    /**
     * 无参 {@code builder()} 后仍可用 {@code id(...)} 补标识，产出同一条自然规则。
     */
    @Test
    void builderWithoutIdStaysUsableUntilIdSpecified() {
        Rule rule = Rule.builder().id("late-id").build();
        assertEquals("late-id", rule.id());

        Rule byType = Rule.builder(RuleType.NATIVE, "typed").build();
        assertEquals("typed", byType.id());
        assertEquals(RuleType.NATIVE, byType.type());
    }

    /**
     * 表达式条件在构造期编译；带点路径经合成标识后由上下文逐段读取。
     */
    @Test
    void whenExpressionCompilesAndResolvesPaths() {
        Rule rule = Rule.definition("amount").when("order.amount >= 100").build();

        assertTrue(rule.matched(AiRuleContext.of(Map.of("order", Map.of("amount", 150)))));
        assertFalse(rule.matched(AiRuleContext.of(Map.of("order", Map.of("amount", 50)))));
        assertTrue(RuleExpression.of("order.amount >= 100").normalized().contains("__rp"),
                "带点路径必须被归一化成合成标识");
    }

    /**
     * 多个 {@code when} 之间是 OR：任一成立即命中。
     */
    @Test
    void multipleWhenConditionsAreOrRelated() {
        Rule rule = Rule.definition("or").when(ctx -> "yes".equals(ctx.get("a")))
                .when(ctx -> ctx.intOf("b", 0) > 10)
                .build();

        assertTrue(rule.matched(AiRuleContext.of(Map.of("a", "yes"))));
        assertTrue(rule.matched(AiRuleContext.of(Map.of("b", 20))));
        assertFalse(rule.matched(AiRuleContext.of(Map.of("a", "no", "b", 5))));
    }

    /**
     * 共享表达式语法：IN / LIKE / BETWEEN（闭区间）/ IS NULL / IS NOT NULL。
     */
    @Test
    void expressionSupportsInLikeBetweenAndNull() {
        assertTrue(matched("status IN ('vip','new')", Map.of("status", "vip")));
        assertFalse(matched("status IN ('vip','new')", Map.of("status", "old")));
        assertTrue(matched("name LIKE 'VIP%'", Map.of("name", "VIP001")));
        assertFalse(matched("name LIKE 'VIP%'", Map.of("name", "normal")));
        assertTrue(matched("amount BETWEEN 10 AND 20", Map.of("amount", 10)), "闭区间含下界");
        assertTrue(matched("amount BETWEEN 10 AND 20", Map.of("amount", 20)), "闭区间含上界");
        assertFalse(matched("amount BETWEEN 10 AND 20", Map.of("amount", 21)));
        assertTrue(matched("remark IS NULL", Map.of("other", 1)), "路径缺失按 null 处理");
        assertFalse(matched("remark IS NULL", Map.of("remark", "x")));
        assertTrue(matched("remark IS NOT NULL", Map.of("remark", "x")));
    }

    /**
     * 缺失路径不抛异常，按条件不成立处理——条件里判空比炸掉更好写。
     */
    @Test
    void missingPathEvaluatesFalseInsteadOfThrowing() {
        Rule rule = Rule.definition("missing").when("missing.amount > 1").build();
        assertFalse(rule.matched(AiRuleContext.of(Map.of("x", 1))));
    }

    /**
     * 空表达式与语法错误都在构造期抛 {@link RuleException}，不拖到执行期。
     */
    @Test
    void invalidExpressionRejectedAtConstruction() {
        assertThrows(RuleException.class, () -> Rule.definition("blank").when("   "));
        assertThrows(RuleException.class, () -> RuleExpression.of(""));
        assertThrows(RuleException.class, () -> RuleExpression.of("amount >"));
    }

    /**
     * RuleSet 按 salience 降序稳定排序；同优先级保持声明顺序。
     */
    @Test
    void ruleSetSortsBySalienceDescendingAndStable() {
        Rule low = Rule.definition("low").salience(1).build();
        Rule high = Rule.definition("high").salience(10).build();
        Rule a = Rule.definition("a").salience(5).build();
        Rule b = Rule.definition("b").salience(5).build();

        RuleSet set = RuleSet.of(low, high, a, b);
        List<String> ids = new ArrayList<>();
        set.rules().forEach(rule -> ids.add(rule.id()));

        assertEquals(List.of("high", "a", "b", "low"), ids);
        assertEquals(4, set.size());
        assertEquals(RuleType.NATIVE, set.type());
        assertEquals(high, set.byId("high"));
        assertNull(set.byId("absent"));
    }

    /**
     * RuleSet 拒绝 null、空集合与重复标识。
     */
    @Test
    void ruleSetRejectsInvalidConfiguration() {
        assertThrows(NullPointerException.class, () -> new RuleSet(null));
        assertThrows(IllegalArgumentException.class, RuleSet::of);

        Rule dup1 = Rule.definition("dup").build();
        Rule dup2 = Rule.definition("dup").build();
        assertThrows(IllegalArgumentException.class, () -> RuleSet.of(dup1, dup2));
    }

    /**
     * 执行器按 salience 顺序执行动作、收集拦截原因并聚合效果。
     */
    @Test
    void executorFiresInSalienceOrderAndCollectsMessages() {
        List<String> order = new ArrayList<>();
        Rule high = Rule.definition("high").salience(10).message("高风险")
                .when(ctx -> true).then(ctx -> order.add("high")).build();
        Rule low = Rule.definition("low").salience(1)
                .when(ctx -> true).then(ctx -> order.add("low")).build();

        RuleResult result = RuleExecutor.of(RuleSet.of(low, high)).execute(Map.of());

        assertEquals(List.of("high", "low"), order);
        assertEquals(List.of("high", "low"), result.fired());
        assertEquals(RuleEffect.NONE, result.effect());
        assertFalse(result.halted());
        assertEquals(Optional.of("高风险"), result.message("high"));
        assertEquals(Optional.empty(), result.message("low"), "未声明 message 不占位");
        assertTrue(result.anyHit());
    }

    /**
     * 有动作的命中进 fired，无动作的命中进 matched，两者不混。
     */
    @Test
    void executorSeparatesFiredFromMatched() {
        Rule conditionOnly = Rule.definition("conditionOnly").when(ctx -> true).build();
        Rule withAction = Rule.definition("withAction").when(ctx -> true)
                .then(ctx -> ctx.set("ran", true)).build();

        RuleResult result = RuleExecutor.of(RuleSet.of(conditionOnly, withAction)).execute(null);

        assertEquals(List.of("withAction"), result.fired());
        assertEquals(List.of("conditionOnly"), result.matched());
        assertEquals(List.of("withAction", "conditionOnly"), result.hitNames());
    }

    /**
     * 命中 HALT 立即中断，后续规则不再求值。
     */
    @Test
    void executorHaltsOnHaltEffect() {
        Rule halt = Rule.definition("halt").salience(10).effect(RuleEffect.HALT)
                .when(ctx -> true).then(ctx -> ctx.set("hit", "halt")).build();
        Rule after = Rule.definition("after").salience(1)
                .when(ctx -> true).then(ctx -> ctx.set("hit", "after")).build();

        RuleResult result = RuleExecutor.of(RuleSet.of(after, halt)).execute(null);

        assertTrue(result.halted());
        assertEquals(RuleEffect.HALT, result.effect());
        assertEquals(List.of("halt"), result.fired());
        assertEquals("halt", result.vars().get("hit"));
    }

    /**
     * to 跳转只在目标规则自身 effect 等于当前累积结论时生效：
     * 结论一致 → 目标规则被再跑一轮；结论不一致 → 链在跳转前断掉。
     */
    @Test
    void jumpFollowsOnlyWhenTargetEffectMatches() {
        Rule matchedA = Rule.definition("a").salience(10).effect(RuleEffect.DENY)
                .when(ctx -> true)
                .then(ctx -> ctx.set("hits", ctx.intOf("hits", 0) + 1))
                .to("b").build();
        Rule matchedB = Rule.definition("b").salience(0).effect(RuleEffect.DENY)
                .when(ctx -> true)
                .then(ctx -> ctx.set("hits", ctx.intOf("hits", 0) + 1)).build();

        RuleResult followed = RuleExecutor.of(RuleSet.of(matchedA, matchedB))
                .execute(new java.util.HashMap<String, Object>());
        assertEquals("b", followed.target());
        // a 一次 + b 首轮一次 + 跳转后 b 再跑一次
        assertEquals(3, ((Number) followed.vars().get("hits")).intValue());

        Rule mismatchB = Rule.definition("b").salience(0).effect(RuleEffect.ALLOW)
                .when(ctx -> true)
                .then(ctx -> ctx.set("hits", ctx.intOf("hits", 0) + 1)).build();
        RuleResult broken = RuleExecutor.of(RuleSet.of(matchedA, mismatchB))
                .execute(new java.util.HashMap<String, Object>());
        assertEquals("b", broken.target());
        // 不一致：b 只在首轮跑一次，跳转不发生
        assertEquals(2, ((Number) broken.vars().get("hits")).intValue());
        assertEquals(RuleEffect.DENY, broken.effect());
        assertFalse(broken.halted());
    }

    /**
     * 规则互相跳转成环时，超过 maxHops 抛 {@link RuleException} 而不是死循环。
     */
    @Test
    void executorRejectsCycleBeyondMaxHops() {
        Rule a = Rule.definition("a").effect(RuleEffect.DENY).when(ctx -> true)
                .then(ctx -> { }).to("b").build();
        Rule b = Rule.definition("b").effect(RuleEffect.DENY).when(ctx -> true)
                .then(ctx -> { }).to("a").build();

        assertThrows(RuleException.class,
                () -> RuleExecutor.of(RuleSet.of(a, b)).execute(null));
    }

    /**
     * to 指向不在集合内的规则属于定义期错误，当场抛而不是静默忽略。
     */
    @Test
    void executorThrowsOnUnknownJumpTarget() {
        Rule a = Rule.definition("a").effect(RuleEffect.DENY).when(ctx -> true)
                .then(ctx -> { }).to("ghost").build();

        assertThrows(RuleException.class,
                () -> RuleExecutor.of(RuleSet.of(a)).execute(null));
    }

    /**
     * 规则声明的变量只在规则命中且有动作时注入最高优先级层；
     * 无动作的规则不进 bind，其声明不影响上下文。
     */
    @Test
    void bindInjectsVariablesOnlyOnFiredRules() {
        Rule withVar = Rule.definition("withVar").var("k", "v")
                .when(ctx -> true)
                .then(ctx -> ctx.set("seen", ctx.get("k")))
                .build();
        RuleResult result = RuleExecutor.of(RuleSet.of(withVar)).execute(null);
        assertTrue(withVar.hasVariables());
        assertEquals("v", result.vars().get("seen"), "动作能读到本规则声明的变量");
        assertEquals("v", result.vars().get("k"), "声明变量进入拍平结果");

        Rule noAction = Rule.definition("noAction").var("k", "v")
                .when(ctx -> true).build();
        RuleResult skipped = RuleExecutor.of(RuleSet.of(noAction)).execute(null);
        assertNull(skipped.vars().get("k"), "无动作命中不注入声明变量");
    }

    /**
     * 结果门户：value/message 缺失返回 empty，heaviest 取更重档位、null 集合为 NONE。
     */
    @Test
    void resultExposesValuesAndAggregatesHeaviest() {
        Rule rule = Rule.definition("r").when(ctx -> true)
                .then(ctx -> ctx.set("x", 1)).build();
        RuleResult result = RuleExecutor.of(RuleSet.of(rule)).execute(null);

        assertEquals(Optional.of(1), result.value("x"));
        assertEquals(Optional.empty(), result.value("absent"));

        RuleResult deny = new RuleResult(RuleEffect.DENY, List.of(), List.of(), null, false,
                Map.of(), Map.of());
        RuleResult halt = new RuleResult(RuleEffect.HALT, List.of(), List.of(), null, true,
                Map.of(), Map.of());

        assertEquals(RuleEffect.HALT, RuleResult.heaviest(List.of(deny, halt)));
        assertEquals(RuleEffect.NONE, RuleResult.heaviest(null));
    }

    /**
     * 效果档位聚合与业务处置解析：HALT 最重，Action 解析忽略大小写空白、未知返回 null。
     */
    @Test
    void effectOrderingAndActionParsing() {
        assertEquals(RuleEffect.NONE, RuleEffect.heavier(null, null));
        assertEquals(RuleEffect.DENY, RuleEffect.heavier(RuleEffect.DENY, RuleEffect.NONE));
        assertEquals(RuleEffect.ERROR, RuleEffect.heavier(RuleEffect.ERROR, RuleEffect.DENY));
        assertEquals(RuleEffect.HALT, RuleEffect.heavier(RuleEffect.DENY, RuleEffect.HALT));

        assertEquals(Action.REJECT, Action.of("reject"));
        assertEquals(Action.PASS, Action.of("  Pass "));
        assertNull(Action.of("unknown"));
        assertNull(Action.of(null));
        assertFalse(Action.REJECT.description().isBlank());
    }

    /**
     * 一个构造器只能成功 build 一次，重复 build 抛 {@link RuleException}。
     */
    @Test
    void builderRejectsReuse() {
        NativeRuleBuilder builder = Rule.definition("once");
        builder.when(ctx -> true).build();
        assertThrows(RuleException.class, builder::build);
    }

    /**
     * RuleSet 只列出真正声明了 to 的规则作为链式标识。
     */
    @Test
    void ruleSetChainedIdsListsOnlyRulesWithTarget() {
        Rule a = Rule.definition("a").when(ctx -> true).to("b").build();
        Rule b = Rule.definition("b").when(ctx -> true).build();

        RuleSet set = RuleSet.of(a, b);
        assertEquals(List.of("a"), set.chainedIds());
        assertEquals("b", a.target());
        assertNull(b.target());
    }

    /**
     * 用表达式构造一条规则并对输入求值。
     */
    private static boolean matched(String expression, Object input) {
        return Rule.definition("probe").when(expression).build()
                .matched(AiRuleContext.of(input));
    }
}
