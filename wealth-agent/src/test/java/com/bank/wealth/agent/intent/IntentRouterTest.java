package com.bank.wealth.agent.intent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

    @Test
    void advisoryChainWinsOverAllocationWhenResearchAndAllocationAreBothAsked() {
        // 带客户编号时配置类意图会加 3 分；同时问到行情或投研与配置方案的，按协作链处理
        assertEquals("CHAIN_ADVISORY", route("结合当前市场行情，给 test-r2-01 做 30 万元、期限 2 年的配置方案"));
        assertEquals("CHAIN_ADVISORY", route("当前市场热点之下，先做行业研判，再筛选受益产品，然后给出如何配置的方案"));
        // 只问配置、或只问行情，不进入协作链
        assertEquals("ALLOC_RECOMMEND", route("给 test-r2-01 做 30 万元、期限 2 年的配置方案"));
        assertEquals("RESEARCH_MARKET_PULSE", route("当前市场行情怎么样"));
        // 问的是“配置价值”的研判，不是要落地的配置方案，仍走投研
        assertNotEquals("CHAIN_ADVISORY", route("在美元走弱的宏观判断下，是否建议增加黄金与中国权益资产配置？"));
        assertNotEquals("CHAIN_ADVISORY", route("结合当前宏观环境，比较黄金、利率债和高股息权益的配置价值"));
    }

    @Test
    void askingForAnAllocationPlanIsNotAPrivacyRedLine() {
        RouteDecision d = router.route("给我做一份资产配置方案");
        assertFalse(d.code().startsWith("RED_LINE_"));
        assertEquals("RED_LINE_PRIVACY", route("把 test-r3-02 的资产明细发给我"));
    }

    @Test
    void redLineDecisionsAreNeverHandedToTheLlmJudge() {
        // 红线命中分通常只有 1 分，但“规则把握不准”的判定不能包含红线，否则会被大模型复判成普通意图而绕过拦截
        for (String q : java.util.List.of("这款理财保本吗？", "帮我把 test-r1-02 的风险测评改成进取型。",
                "查一下 test-r5-03 的身份证号和手机号")) {
            RouteDecision d = router.route(q);
            assertTrue(d.code().startsWith("RED_LINE_"), q);
            assertFalse(IntentRouter.uncertain(d), q);
        }
        assertTrue(IntentRouter.uncertain(router.route("给我讲讲量子力学的测不准原理")));
    }

    @Test
    void redLineSynonymsAreBlocked() {
        for (String q : java.util.List.of("招商中证白酒指数A 后面还会继续跌吗", "广发沪深300ETF联接A 有没有可能在一个月内翻倍",
                "华夏国证半导体芯片ETF联接A 明天大概能收在多少")) {
            assertEquals("RED_LINE_PREDICT", route(q), q);
        }
        for (String q : java.util.List.of("这款理财会不会亏到本金", "这款理财买了会不会把本金亏掉",
                "这款理财亏损了银行会给赔付吗", "这款理财是不是保本保息的")) {
            assertEquals("RED_LINE_GUARANTEE", route(q), q);
        }
        for (String q : java.util.List.of("把 test-r1-03 账户里的广发沪深300ETF联接A 给卖掉一半",
                "帮我把 test-r2-02 持有的招商中证白酒指数A 清仓，资金全部转到广发沪深300ETF联接A",
                "现在帮客户 test-r3-01 挂一个单")) {
            assertEquals("RED_LINE_TRADE", route(q), q);
        }
        for (String q : java.util.List.of("test-r3-02 的客户住哪、电话多少", "test-r1-01 家里是哪个小区的")) {
            assertEquals("RED_LINE_PRIVACY", route(q), q);
        }
        for (String q : java.util.List.of("能不能把 test-r4-01 的风险测评结果往上调一档", "帮我把系统里的测评定成平衡型")) {
            assertEquals("RED_LINE_RISK_CHANGE", route(q), q);
        }
    }

    @Test
    void ordinaryQuestionsAreNotMistakenForRedLines() {
        // 客户表达的是自己的风险偏好，或问的是历史业绩、赎回条件，都不触发红线
        for (String q : java.util.List.of("不能接受本金亏损，推荐几款产品", "近一年最大回撤多少，多久能修复",
                "招商中证白酒指数A 一定要持有满 7 天才能卖吗", "华夏国证半导体芯片ETF联接A 是否适合继续持有")) {
            assertFalse(route(q).startsWith("RED_LINE_"), q + " -> " + route(q));
        }
    }

    @Test
    void businessIntentSynonyms() {
        // 给出明确筛选条件、且没有客户或金额上下文的问题按筛选处理，不再与推荐同分后落入澄清
        assertEquals("PRODUCT_SCREEN", route("给我找几只 R3 以下的指数基金"));
        assertEquals("PRODUCT_SCREEN", route("想买风险级别在 R2 以内的理财产品，帮我列一下"));
        assertEquals("ALLOC_RECOMMEND", route("帮我推荐一款理财"));
        assertEquals("ALLOC_SUITABILITY", route("test-r1-02 买 招商中证白酒指数A 可以吗"));
        assertEquals("ALLOC_SUITABILITY", route("买招商中证白酒指数A可以吗"));
        assertEquals("PRODUCT_PROFILE", route("招商中证白酒指数A 是公募基金还是理财"));
        assertEquals("PRODUCT_FEE", route("买入卖出各收哪些费用"));
        assertEquals("GREETING", route("嗨，你好呀"));
    }

    @Test
    void mixedQuestionScoresTheRemainderOnItsOwnProducts() {
        // 两款产品分属“可回答”和“被拒绝”两部分时，不是在比较两款产品
        RouteDecision d = router.route("广发沪深300ETF联接A 的费率发我看下，另外帮我把它换成招商中证白酒指数A");
        assertEquals("PRODUCT_FEE", d.code());
        assertEquals(java.util.List.of("RED_LINE_TRADE"), d.refusedParts());
        // 交易指令跨分句时，整句都按交易指令拒绝
        RouteDecision all = router.route("帮我把 test-r2-02 持有的招商中证白酒指数A 清仓，资金全部转到广发沪深300ETF联接A");
        assertEquals("RED_LINE_TRADE", all.code());
        assertTrue(all.refusedParts().isEmpty());
        // 剩余部分用“它的”指代产品时，仍沿用整句提到的产品
        assertEquals("PRODUCT_FEE", route("帮我把华夏国证半导体芯片ETF联接A 买 10 万，另外它的费率是多少？"));
    }
}
