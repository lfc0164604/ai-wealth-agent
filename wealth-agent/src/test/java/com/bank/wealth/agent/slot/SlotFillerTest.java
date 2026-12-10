package com.bank.wealth.agent.slot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** 槽位抽取。金额、期限、风险偏好的说法在真实对话里很口语化，这里固定住各类说法的解析结果。 */
class SlotFillerTest {
    private final SlotFiller filler = new SlotFiller();

    @Test
    void amountAndHorizon() {
        SlotFiller.Slots s = filler.extract("我有 30 万，打算放 6 个月");
        assertEquals(30.0, s.amountWan());
        assertEquals(6, s.horizonMonths());
    }

    @Test
    void horizonInDaysAndYears() {
        assertEquals(2, filler.extract("投资 60 天").horizonMonths());
        assertEquals(12, filler.extract("投资一年").horizonMonths());
        assertEquals(6, filler.extract("半年内要用").horizonMonths());
    }

    @Test
    void colloquialRiskPreferenceIsLowRisk() {
        // 回归用例：曾因正则分组判断错误，“只求稳”被解析成进取型 R5
        SlotFiller.Slots s = filler.extract("30万、6个月、只求稳");
        assertEquals(2, s.riskLevel());
        assertEquals("稳健型", s.riskLabel());
    }

    @Test
    void explicitRiskCodesAndLabels() {
        assertEquals(5, filler.extract("我是进取型客户").riskLevel());
        assertEquals(3, filler.extract("最多 R3 的产品").riskLevel());
        assertEquals(1, filler.extract("我是保守型").riskLevel());
    }

    @Test
    void nothingRecognized() {
        SlotFiller.Slots s = filler.extract("帮我推荐一款理财");
        assertNull(s.amountWan());
        assertNull(s.horizonMonths());
        assertNull(s.riskLevel());
    }
}
