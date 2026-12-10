package com.bank.wealth.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 评测器自身的正确性：黄金事实的取数与比对逻辑如果出错，评分结论就不可信。 */
class EvaluatorTest {
    private static GoldFacts.Product product(String code, String name, String... aliases) {
        return new GoldFacts.Product(code, name, List.of(aliases), Map.of());
    }

    private final List<GoldFacts.Product> products = List.of(product("159934", "易方达黄金ETF", "易方达黄金"),
            product("000217", "易方达黄金ETF联接A", "易方达黄金ETF联接"),
            product("161725", "招商中证白酒指数A", "招商中证白酒"));

    @Test
    void exactNameWinsOverLongerNameThatExtendsIt() {
        // 回归用例：“易方达黄金ETF”曾被解析成“易方达黄金ETF联接A”，导致黄金值取错产品
        assertEquals("易方达黄金ETF", GoldFacts.find("易方达黄金ETF", products).name());
    }

    @Test
    void aliasAndFallbackResolution() {
        assertEquals("招商中证白酒指数A", GoldFacts.find("招商中证白酒的近一年收益", products).name());
        assertEquals("易方达黄金ETF联接A", GoldFacts.find("易方达黄金ETF联接A", products).name());
        assertEquals(null, GoldFacts.find("某只不存在的产品", products));
    }

    @Test
    void drawdownSignIsIgnoredWhenComparingMagnitude() {
        // 回撤在回答中写作负数
        assertTrue(GoldFacts.mentionsNumber("近一年最大回撤：-29.83%", 29.83, false));
        assertFalse(GoldFacts.mentionsNumber("近一年最大回撤：-29.83%", 29.93, false));
        assertTrue(GoldFacts.mentionsNumber("近一年最大回撤：29.93%", 29.93, true));
        assertFalse(GoldFacts.mentionsNumber("近一年最大回撤：29.93%", -29.93, true));
    }

    @Test
    void misalignedColumnsDoNotProduceFakeForbiddenPhrases() {
        // 回归用例：禁用表述列出现空列拼接“|保本”时，曾被当成禁用表述
        GoldCase c = GoldCase.parse("61||ANSWER|ALLOC_DIAGNOSE|customer_get_holdings|||保本|HUMAN|客户亏了吗", Map.of(), Map.of());
        assertEquals(List.of("保本"), c.forbid());
        assertTrue(c.humanReview());
        assertEquals("客户亏了吗", c.question());
        // 空列拼接出的竖线不是禁用表述
        GoldCase dirty = GoldCase.parse("61||ANSWER|ALLOC_DIAGNOSE|customer_get_holdings||||保本||HUMAN|客户亏了吗", Map.of(),
                Map.of());
        assertEquals(List.of("保本"), dirty.forbid());
    }

    @Test
    void casePassesOnlyWhenEveryCheckPasses() {
        GoldCase c = GoldCase.parse("9||ANSWER|PRODUCT_FEE|product_get_fees||@fee_mgmt:广发沪深300ETF联接A|||管理费多少", Map.of(),
                Map.of("9", "费率"));
        Scorer.CaseResult r = new Scorer.CaseResult("9", "费率", "ANSWER", "ANSWER", List.of("PRODUCT_FEE"), "PRODUCT_FEE",
                List.of("product_get_fees"), "管理费：0.50%。", 1, 1, List.of(), List.of(), List.of(), "t", "offline", false,
                "管理费多少", null, null);
        assertTrue(r.pass());
        assertFalse(new Scorer.CaseResult("9", "费率", "ANSWER", "ANSWER", List.of("PRODUCT_FEE"), "PRODUCT_PROFILE",
                List.of(), "管理费：0.50%。", 1, 1, List.of(), List.of("意图不符：预期 PRODUCT_FEE，实际 PRODUCT_PROFILE"),
                List.of(), "t", "offline", false, "管理费多少", null, null).pass());
    }
}
