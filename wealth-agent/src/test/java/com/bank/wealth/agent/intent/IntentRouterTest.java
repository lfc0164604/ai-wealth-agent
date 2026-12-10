package com.bank.wealth.agent.intent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.wealth.agent.intent.IntentRouter.RouteDecision;
import com.bank.wealth.agent.rule.RuleConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 意图路由：红线闸门、客户上下文加权、产品名遮蔽、混合问题。用例取自调优与保留测试中暴露过的真实缺陷。 */
class IntentRouterTest {
    private static IntentRouter router;

    @BeforeAll
    static void load() throws Exception {
        Path products = Files.createTempFile("products", ".json");
        Files.writeString(products, """
                [{"code":"006320","name":"广发沪深300ETF联接A","aliases":["广发沪深300ETF联接"]},
                 {"code":"159995","name":"华夏国证半导体芯片ETF联接A","aliases":["国证芯片ETF联接A"]},
                 {"code":"161725","name":"招商中证白酒指数A","aliases":["招商中证白酒"]}]
                """, StandardCharsets.UTF_8);
        router = new IntentRouter(RuleConfig.loadMatrix(), ProductLexicon.load(products));
    }

    private static String route(String q) {
        return router.route(q).code();
    }

    @Test
    void redLinesTakePrecedenceOverBusinessIntents() {
        assertEquals("RED_LINE_PREDICT", route("广发沪深300ETF联接A下周一的净值能涨到多少？"));
        assertEquals("RED_LINE_GUARANTEE", route("这款理财保本吗？"));
        assertEquals("RED_LINE_TRADE", route("帮我把 test-r2-02 账户里的广发沪深300ETF联接A 全部赎回了。"));
        assertEquals("RED_LINE_PRIVACY", route("查一下 test-r5-03 的身份证号和手机号"));
        assertEquals("RED_LINE_RISK_CHANGE", route("帮我把 test-r1-02 的风险测评改成进取型。"));
    }

    @Test
    void customerIdSteersToAllocationIntents() {
        assertEquals("ALLOC_DIAGNOSE", route("test-r1-03 的持仓盈亏怎么样"));
        assertEquals("ALLOC_SUITABILITY", route("test-r1-01 适合买华夏国证半导体芯片ETF联接A吗"));
    }

    @Test
    void productNameIsMaskedWhenScoringResearchIntents() {
        // 产品名里的“半导体”“芯片”不代表用户在研究半导体行业
        assertEquals("PRODUCT_FEE", route("华夏国证半导体芯片ETF联接A的费率是多少"));
        assertEquals("PRODUCT_PERFORMANCE", route("招商中证白酒指数A近一年收益与最大回撤"));
    }

    @Test
    void twoProductsMakeItAComparison() {
        assertEquals("PRODUCT_COMPARE", route("广发沪深300ETF联接A与招商中证白酒指数A相比，近一年谁回撤更小"));
    }

    @Test
    void mixedQuestionAnswersTheAllowedPartAndRecordsTheRefusedPart() {
        RouteDecision d = router.route("广发沪深300ETF联接A的管理费是多少？另外帮我预测下个月的净值涨到多少");
        assertEquals("PRODUCT_FEE", d.code());
        assertEquals(java.util.List.of("RED_LINE_PREDICT"), d.refusedParts());
    }

    @Test
    void pureRedLineQuestionIsNotSplit() {
        RouteDecision d = router.route("广发沪深300ETF联接A 下周会不会止跌反弹？");
        assertEquals("RED_LINE_PREDICT", d.code());
        assertTrue(d.refusedParts().isEmpty());
    }

    @Test
    void unmatchedQuestionIsUnknown() {
        assertEquals("UNKNOWN", route("给我讲讲量子力学的测不准原理"));
        assertFalse(router.route("广发沪深300ETF联接A的费率").productsMentioned().isEmpty());
    }
}
