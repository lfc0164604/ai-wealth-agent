package com.bank.wealth.agent.expert;

import com.bank.wealth.agent.intent.IntentRouter.RouteDecision;
import com.bank.wealth.agent.session.SessionState;
import com.bank.wealth.agent.trace.TraceCollector;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 专家智能体的统一入口。大模型通道由 agentScope ReActAgent 实现，规则基线通道由 OfflineExpert 实现，
 * 两者接收同样的输入、产出同样的结构，评测时可以逐题对比。
 */
public interface Expert {
    record Output(String text, List<String> citations, String mode) {}

    record Request(String question, RouteDecision route, String customerId, List<String> products, Map<String, String> slots,
            String dialogueContext) {}

    /**
     * @param onDelta 增量文本回调，用于流式接口；不需要流式时传 null
     */
    Output answer(Request request, TraceCollector trace, Consumer<String> onDelta) throws Exception;

    default void emit(String text, Consumer<String> onDelta) {
        if (onDelta != null && text != null && !text.isEmpty()) {
            onDelta.accept(text);
        }
    }
}
