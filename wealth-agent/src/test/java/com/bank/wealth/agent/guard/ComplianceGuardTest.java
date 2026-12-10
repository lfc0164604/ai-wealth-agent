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
}
