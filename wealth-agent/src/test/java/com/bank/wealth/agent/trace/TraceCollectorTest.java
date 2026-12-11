package com.bank.wealth.agent.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 调用链收集：大模型通道的工具返回由事件流登记为数字依据，技能正文不算。 */
class TraceCollectorTest {
    @Test
    void toolResultsBecomeEvidenceButSkillTextDoesNot() {
        TraceCollector trace = new TraceCollector("t-1");
        trace.onEvent("product", new ToolCallStartEvent("reply", "call-skill", TraceCollector.SKILL_LOAD_TOOL));
        trace.onEvent("product", new ToolResultTextDeltaEvent("reply", "call-skill", TraceCollector.SKILL_LOAD_TOOL,
                "作答规范：管理费写成 99.99% 这样的形式"));
        trace.onEvent("product", new ToolResultEndEvent("reply", "call-skill", TraceCollector.SKILL_LOAD_TOOL,
                ToolResultState.SUCCESS));
        trace.onEvent("product", new ToolCallStartEvent("reply", "call-fee", "product_get_fees"));
        trace.onEvent("product", new ToolResultTextDeltaEvent("reply", "call-fee", "product_get_fees",
                "{\"management\":0.5,\"custodian\":0.1}"));
        trace.onEvent("product", new ToolResultEndEvent("reply", "call-fee", "product_get_fees", ToolResultState.SUCCESS));

        assertEquals("{\"management\":0.5,\"custodian\":0.1}\n", trace.evidence());
        assertEquals(List.of("product_get_fees"), trace.toolCalls().stream().map(TraceCollector.ToolCall::tool).toList());
        assertEquals(1, trace.skillsLoaded().size());
    }
}
