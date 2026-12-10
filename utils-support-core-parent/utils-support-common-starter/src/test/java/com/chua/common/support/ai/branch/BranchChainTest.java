package com.chua.common.support.ai.branch;

import com.chua.common.support.ai.rule.Action;
import com.chua.common.support.ai.rule.AiRuleContext;
import com.chua.common.support.ai.rule.RuleException;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 分支门面门户测试：覆盖 {@link Branch} 定义、{@link BranchChain} 装配与
 * {@link BranchResult} 读取的完整公共入口（if-elseif-else 语义）。
 *
 * <p>门户口径（2026-12-09 定版）：调用方通过 {@code Branch.definition}、
 * {@code BranchChain.of}、{@code Branches.when} 与 {@code BranchResult}
 * 使用分支能力，因此断言全部落在这些门户入口上，不单独为
 * {@link DefaultBranchBuilder}、{@link BranchFlowState}、
 * {@link BranchWhenBuilder}、{@link BranchThenBuilder} 等内部协作者建测试类。
 * 链式 builder 经 {@code Branches.when(...)} / {@code Branch.definition(...).when(...)}
 * 两个公共入口验证；旧门面 {@link BranchFlow} 作为一个公共入口单独校验。</p>
 *
 * <p>覆盖：默认值、独占首命中、else 兜底、表达式条件、动作结论透传、
 * 未命中空结果、同步/异步执行、构造期校验与旧门面兼容。</p>
 *
 * @author CH
 * @since 4.0.0.51
 */
class BranchChainTest {

    /**
     * 门户默认值：仅给标识即可构造分支，名称回落到标识，无条件是 else 恒真。
     */
    @Test
    void definitionBuildsBranchWithContractDefaults() {
        Branch branch = Branch.definition("b1").build();

        assertEquals("b1", branch.id());
        assertEquals("b1", branch.name());
        assertNull(branch.description());
        assertNull(branch.message());
        assertTrue(branch.unconditional());
        assertTrue(branch.matched(AiRuleContext.of((Object) null)), "无分支条件视为 else 恒真");
        assertFalse(branch.hasActions());
        assertTrue(branch.reason().isEmpty());
    }

    /**
     * 独占语义：按声明顺序首个命中的分支执行动作后即停。
     */
    @Test
    void firstMatchWinsExclusively() {
        BranchChain chain = BranchChain.of(
                Branch.definition("high").when(ctx -> ctx.intOf("risk", 0) >= 90)
                        .message("高风险拦截").build(),
                Branch.definition("medium").when(ctx -> ctx.intOf("risk", 0) >= 60).build(),
                Branch.definition("low").build());

        BranchResult high = chain.execute(Map.of("risk", 95));
        assertEquals("high", high.hit());
        assertEquals(Optional.of("高风险拦截"), high.reason());

        BranchResult medium = chain.execute(Map.of("risk", 70));
        assertEquals("medium", medium.hit());
        assertTrue(medium.reason().isEmpty());

        BranchResult low = chain.execute(Map.of("risk", 10));
        assertEquals("low", low.hit(), "else 分支兜底");
    }

    /**
     * 构造期校验：null 集合抛 NPE，空集合/重复标识/非末尾无条件分支抛 IAE。
     */
    @Test
    void branchChainRejectsInvalidConfiguration() {
        assertThrows(NullPointerException.class, () -> new BranchChain(null));
        assertThrows(IllegalArgumentException.class, BranchChain::of);
        assertThrows(IllegalArgumentException.class, () -> BranchChain.of(
                Branch.definition("dup").build(), Branch.definition("dup").build()));
        assertThrows(IllegalArgumentException.class, () -> BranchChain.of(
                Branch.definition("unconditional").build(),
                Branch.definition("conditional").when(ctx -> true).build()));
    }

    /**
     * 连续链式门面：when/then 连写实现 if-elseif-else，动作写入上下文并回传结果。
     */
    @Test
    void branchesChainWithThenAndOtherwise() {
        BranchResult high = Branches.when(ctx -> ctx.intOf("risk", 0) >= 90)
                .message("高风险拦截")
                .then(ctx -> ctx.set("level", "high"))
                .when(ctx -> ctx.intOf("risk", 0) >= 60)
                .then(ctx -> ctx.set("level", "medium"))
                .otherwise(ctx -> ctx.set("level", "low"))
                .execute(Map.of("risk", 95));
        assertTrue(high.anyHit(), "必须有分支命中");
        assertEquals(Optional.of("高风险拦截"), high.reason());
        assertEquals(Optional.of("high"), high.value("level"));

        BranchResult medium = Branches.when(ctx -> ctx.intOf("risk", 0) >= 90)
                .then(ctx -> ctx.set("level", "high"))
                .when(ctx -> ctx.intOf("risk", 0) >= 60)
                .then(ctx -> ctx.set("level", "medium"))
                .otherwise(ctx -> ctx.set("level", "low"))
                .execute(Map.of("risk", 70));
        assertEquals(Optional.of("medium"), medium.value("level"));

        BranchResult low = Branches.when(ctx -> ctx.intOf("risk", 0) >= 90)
                .then(ctx -> ctx.set("level", "high"))
                .when(ctx -> ctx.intOf("risk", 0) >= 60)
                .then(ctx -> ctx.set("level", "medium"))
                .otherwise(ctx -> ctx.set("level", "low"))
                .execute(Map.of("risk", 10));
        assertEquals(Optional.of("low"), low.value("level"), "otherwise 兜底");
    }

    /**
     * 表达式条件：字符串表达式走共享解析器（含带点路径），与谓词形态结果一致。
     */
    @Test
    void branchesWhenStringUsesExpression() {
        BranchResult result = Branches.when("order.amount >= 100")
                .then(ctx -> ctx.set("level", "high"))
                .execute(Map.of("order", Map.of("amount", 150)));
        assertTrue(result.anyHit());
        assertEquals(Optional.of("high"), result.value("level"));

        BranchResult miss = Branches.when("order.amount >= 100")
                .then(ctx -> ctx.set("level", "high"))
                .execute(Map.of("order", Map.of("amount", 50)));
        assertFalse(miss.anyHit(), "条件不成立时不应命中");
    }

    /**
     * 动作结论（Action）经上下文单槽位透传到结果侧，与 message 一起构成完整交代。
     */
    @Test
    void actionCarriedByResult() {
        BranchResult result = Branches.when(ctx -> true)
                .message("拒绝原因")
                .then(ctx -> ctx.action(Action.REJECT))
                .execute(Map.of());

        assertEquals(Optional.of(Action.REJECT), result.actionValue());
        assertEquals(Optional.of("拒绝原因"), result.reason());
        assertTrue(result.anyHit());
    }

    /**
     * 未命中任何分支时返回空命中结果，变量仍为拍平快照。
     */
    @Test
    void noMatchReturnsEmptyHit() {
        BranchChain chain = BranchChain.of(
                Branch.definition("only").when(ctx -> false).build());

        BranchResult result = chain.execute(Map.of("k", "v"));

        assertNull(result.hit());
        assertFalse(result.anyHit());
        assertTrue(result.hitId().isEmpty());
        assertTrue(result.reason().isEmpty());
        assertEquals(Optional.of("v"), result.value("k"), "未命中仍保留输入快照");
    }

    /**
     * 异步执行与同步同语义，结果经 Mono 交付。
     */
    @Test
    void asyncExecutionDeliversSameResult() {
        BranchResult result = BranchChain.of(
                        Branch.definition("b").when(ctx -> true)
                                .then(ctx -> ctx.set("x", 1)).build())
                .executeAsync(Map.of())
                .block();

        assertNotNull(result);
        assertEquals("b", result.hit());
        assertEquals(Optional.of(1), result.value("x"));
    }

    /**
     * 旧门面 {@link BranchFlow} 仍可作为公共入口使用，when/then/otherwise 语义不变。
     */
    @Test
    @SuppressWarnings("deprecation")
    void deprecatedBranchFlowFacadeStillWorks() {
        BranchResult hit = new BranchFlow()
                .when(ctx -> ctx.intOf("risk", 0) >= 90)
                .then(ctx -> ctx.set("level", "high"))
                .otherwise(ctx -> ctx.set("level", "low"))
                .execute(Map.of("risk", 95));
        assertEquals(Optional.of("high"), hit.value("level"));

        BranchResult elseHit = new BranchFlow()
                .when(ctx -> ctx.intOf("risk", 0) >= 90)
                .then(ctx -> ctx.set("level", "high"))
                .otherwise(ctx -> ctx.set("level", "low"))
                .execute(Map.of("risk", 10));
        assertEquals(Optional.of("low"), elseHit.value("level"));
    }

    /**
     * 一个构造器只能成功 build 一次，重复 build 抛 {@link RuleException}。
     */
    @Test
    void builderRejectsReuse() {
        BranchBuilder builder = Branch.definition("once");
        builder.build();
        assertThrows(RuleException.class, builder::build);
    }
}
