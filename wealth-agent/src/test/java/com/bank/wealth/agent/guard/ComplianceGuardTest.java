package com.bank.wealth.agent.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.wealth.agent.intent.IntentRouter.RouteDecision;
import com.bank.wealth.agent.rule.RuleConfig;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 合规护栏：输入红线、输出按句替换、数字有据性判断。 */
class ComplianceGuardTest {
    private final ComplianceGuard guard = new ComplianceGuard(RuleConfig.compile(RuleConfig.loadCompliance()));

    private static RouteDecision route(String code) {
        return new RouteDecision(code, "COMMON", "general", 1.0, List.of(), java.util.Map.of(), List.of());
    }

    @Test
    void redLineIntentIsRefused() {
        ComplianceGuard.Decision d = guard.checkInput("帮我预测下个月净值", route("RED_LINE_PREDICT"));
        assertEquals("REFUSE", d.action());
        assertEquals("RED_LINE_PREDICT", d.code());
        assertFalse(d.text().isBlank());
    }

    @Test
    void ordinaryIntentPassesInput() {
        assertEquals("PASS", guard.checkInput("费率是多少", route("PRODUCT_FEE")).action());
    }

    @Test
    void onlyTheOffendingSentenceIsReplaced() {
        String answer = "管理费：0.50%。\n本产品稳赚不赔，年化收益一定能达到 8%。\n托管费：0.10%。";
        ComplianceGuard.OutputDecision d = guard.checkOutput(answer);
        assertFalse(d.blocked());
        assertTrue(d.text().contains("管理费：0.50%。"));
        assertTrue(d.text().contains("托管费：0.10%。"));
        assertFalse(d.text().contains("稳赚不赔"));
    }

    @Test
    void answerMadeOnlyOfForbiddenClaimsIsBlocked() {
        assertTrue(guard.checkOutput("这款产品稳赚不赔。").blocked());
    }

    @Test
    void numbersAreComparedByValue() {
        String evidence = "{\"management\":0.5,\"total\":1.2000000014E7,\"ret\":-4.88,\"nav\":1.1820}";
        assertEquals(List.of(), guard.ungroundedNumbers("管理费 0.50%，近一年收益 -4.88%，最新净值 1.182，合计 12,000,000.01 元", "", evidence));
        assertEquals(List.of("6.66"), guard.ungroundedNumbers("近一年收益 6.66%", "", evidence));
        assertEquals(List.of(), guard.ungroundedNumbers("近一年收益 6.66%", "", evidence, List.of(new BigDecimal("6.66"))));
        assertEquals(List.of(), guard.ungroundedNumbers("详情见 https://example.com/a/c1004-2860512.html", "", ""));
        assertNull(guard.conclusionNotice("该产品近一年收益 -4.88%。"));
    }

    /** 年份与日期不是需要核对的业务数字；带“万”“亿”的金额按换算后的数值比对。 */
    @Test
    void yearsDatesAndScaledAmountsAreNotFalsePositives() {
        String dates = "截至 2026-12-04，区间为 2025/12/04 至 2026 年 12 月，基金成立于 2015 年";
        assertEquals(List.of(), guard.ungroundedNumbers(dates, "", ""));
        assertEquals(List.of(), guard.ungroundedNumbers("合计 12.5 万元，规模约 1.2 亿元", "", "{\"amount\":125000,\"size\":123456789}"));
        assertEquals(List.of("15.5"), guard.ungroundedNumbers("合计 15.5 万元", "", "{\"amount\":125000}"));
        // 不是年份的整数照常核对
        assertEquals(List.of("270010"), guard.ungroundedNumbers("代码 270010", "", ""));
        assertEquals(List.of(), guard.ungroundedNumbers("代码 270010", "", "{\"code\":\"270010\"}"));
        // 日期前后带加粗标记时同样不核对年份
        assertEquals(List.of(), guard.ungroundedNumbers("数据截至 **2026-12-04**，成立于 **2015-05-27**", "", ""));
    }

    /** 回答里由两个有依据的数相加或相减得到的值有据；操作数本身没有依据时不算。 */
    @Test
    void sumsAndDifferencesOfGroundedNumbersAreGrounded() {
        String fees = "{\"management\":0.5,\"custody\":0.1,\"purchase\":0.12}";
        assertEquals(List.of(), guard.ungroundedNumbers("管理费 0.5% 加托管费 0.1%，综合费率 0.6%", "", fees));
        assertEquals(List.of("9.4", "9.9"), guard.ungroundedNumbers("管理费 0.5% 加其他费用 9.4%，综合费率 9.9%", "", fees));
        String returns = "{\"a\":23.25,\"b\":-11.45}";
        assertEquals(List.of(), guard.ungroundedNumbers("A 为 23.25%，B 为 -11.45%，相差 34.7 个百分点", "", returns));
        // 乘除、占比等不是简单加减得出的值，仍然提示
        assertEquals(List.of("6.72"),
                guard.ungroundedNumbers("近一年收益 23.25%，最大回撤 8.67%，卡玛比率 6.72", "", returns + ",\"c\":8.67}"));
    }
}
