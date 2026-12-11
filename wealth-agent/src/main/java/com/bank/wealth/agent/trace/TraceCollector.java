package com.bank.wealth.agent.trace;

import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 单次问答的调用链收集器：由 agentScope 事件流驱动，记录模型调用、技能加载、工具调用与首字时间。
 * 规则基线通道不经事件流，通过 recordToolCall / recordModelCall 写入同一种结构，两条通道的调用链口径一致。
 */
public final class TraceCollector {
    public static final String SKILL_LOAD_TOOL = "load_skill_through_path";

    public record ToolCall(String agent, String callId, String tool, long startMs, long endMs, String state) {}

    public record ModelCall(String agent, long startMs, long endMs, Integer inputTokens, Integer outputTokens) {}

    public record SkillLoad(String agent, long atMs, String state) {}

    /** 每次工具调用、模型调用、技能加载在控制台各打印一行，带调用链编号，便于对照页面操作回看。 */
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TraceCollector.class);

    private final String traceId;
    private final long startNanos = System.nanoTime();
    private final Instant startedAt = Instant.now();
    private final List<ToolCall> toolCalls = new CopyOnWriteArrayList<>();
    private final List<ModelCall> modelCalls = new CopyOnWriteArrayList<>();
    private final List<SkillLoad> skillsLoaded = new CopyOnWriteArrayList<>();
    private final List<String> agents = new CopyOnWriteArrayList<>();
    private final Map<String, Long> toolStart = new ConcurrentHashMap<>();
    private final Map<String, Long> modelStart = new ConcurrentHashMap<>();
    private final StringBuilder evidence = new StringBuilder();
    private final List<Map<String, Object>> derived = new CopyOnWriteArrayList<>();
    private volatile long firstTokenMs = -1;

    public TraceCollector(String traceId) {
        this.traceId = traceId;
    }

    private long elapsedMs() {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    public String traceId() {
        return traceId;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public void enterAgent(String agent) {
        if (!agents.contains(agent)) {
            agents.add(agent);
        }
    }

    /** 工具返回的原文，用于输出护栏判断回答中的数字是否有数据依据。规则通道在调用工具时写入，大模型通道由事件流写入。 */
    public void addEvidence(String text) {
        if (text != null) {
            evidence.append(text).append('\n');
        }
    }

    public String evidence() {
        return evidence.toString();
    }

    /** 登记一个由规则引擎计算得出的数值及其计算式，使回答中的派生数字可追溯。 */
    public void addDerived(String expr, double value) {
        derived.add(Map.of("expr", expr, "value", BigDecimal.valueOf(value)));
    }

    /** 已登记的派生值，输出护栏据此判断回答中的数字是否有依据。 */
    public List<BigDecimal> derivedValues() {
        return derived.stream().map(d -> (BigDecimal) d.get("value")).toList();
    }

    public List<Map<String, Object>> derivedFacts() {
        return List.copyOf(derived);
    }

    public void recordToolCall(String agent, String tool, long startMs, long endMs, String state) {
        enterAgent(agent);
        toolCalls.add(new ToolCall(agent, tool, tool, startMs, endMs, state));
        log.info("[{}] 工具调用 {}.{} -> {}，耗时 {}ms", traceId, agent, tool, state, endMs - startMs);
    }

    public void recordModelCall(String agent, long startMs, long endMs, Integer inputTokens, Integer outputTokens) {
        enterAgent(agent);
        modelCalls.add(new ModelCall(agent, startMs, endMs, inputTokens, outputTokens));
        logModelCall(agent, startMs, endMs, inputTokens, outputTokens);
    }

    private void logModelCall(String agent, long startMs, long endMs, Integer inputTokens, Integer outputTokens) {
        log.info("[{}] 模型调用 {} 结束，耗时 {}ms，输入 {} tokens，输出 {} tokens", traceId, agent, endMs - startMs,
                inputTokens, outputTokens);
    }

    public void onEvent(String agent, AgentEvent event) {
        switch (event) {
            case ToolCallStartEvent e -> {
                toolStart.put(e.getToolCallId(), elapsedMs());
                if (!SKILL_LOAD_TOOL.equals(e.getToolCallName())) {
                    log.info("[{}] 工具调用 {}.{} 开始", traceId, agent, e.getToolCallName());
                }
            }
            case ToolResultEndEvent e -> {
                long end = elapsedMs();
                long start = toolStart.getOrDefault(e.getToolCallId(), end);
                if (SKILL_LOAD_TOOL.equals(e.getToolCallName())) {
                    skillsLoaded.add(new SkillLoad(agent, start, String.valueOf(e.getState())));
                    log.info("[{}] 技能加载 {} -> {}，耗时 {}ms", traceId, agent, e.getState(), end - start);
                } else {
                    toolCalls.add(new ToolCall(agent, e.getToolCallId(), e.getToolCallName(), start, end,
                            String.valueOf(e.getState())));
                    log.info("[{}] 工具调用 {}.{} -> {}，耗时 {}ms", traceId, agent, e.getToolCallName(), e.getState(),
                            end - start);
                }
            }
            case ModelCallStartEvent e -> modelStart.put(e.getReplyId(), elapsedMs());
            case ToolResultTextDeltaEvent e -> {
                // 技能正文只是作答规范，其中的示例数字不构成数据依据；其余工具返回的原文都作为依据
                if (!SKILL_LOAD_TOOL.equals(e.getToolCallName())) {
                    addEvidence(e.getDelta());
                }
            }
            case ModelCallEndEvent e -> {
                long end = elapsedMs();
                long start = modelStart.getOrDefault(e.getReplyId(), end);
                Integer in = e.getUsage() == null ? null : e.getUsage().getInputTokens();
                Integer out = e.getUsage() == null ? null : e.getUsage().getOutputTokens();
                modelCalls.add(new ModelCall(agent, start, end, in, out));
                logModelCall(agent, start, end, in, out);
            }
            case TextBlockDeltaEvent e -> {
                if (firstTokenMs < 0 && !e.getDelta().isEmpty()) {
                    firstTokenMs = elapsedMs();
                }
            }
            default -> { }
        }
    }

    /** 未经模型生成的直接回复（澄清、拒答）也算一次首字输出。 */
    public void markFirstToken() {
        if (firstTokenMs < 0) {
            firstTokenMs = elapsedMs();
        }
    }

    public long firstTokenMs() {
        return firstTokenMs < 0 ? elapsedMs() : firstTokenMs;
    }

    public long totalMs() {
        return elapsedMs();
    }

    public List<ToolCall> toolCalls() {
        return List.copyOf(toolCalls);
    }

    public List<ModelCall> modelCalls() {
        return List.copyOf(modelCalls);
    }

    public List<SkillLoad> skillsLoaded() {
        return List.copyOf(skillsLoaded);
    }

    public List<String> agents() {
        return List.copyOf(agents);
    }

    public Map<String, Object> toMap() {
        return Map.ofEntries(
                Map.entry("trace_id", traceId),
                Map.entry("started_at", startedAt.toString()),
                Map.entry("agents", agents()),
                Map.entry("skills_loaded", skillsLoaded()),
                Map.entry("model_calls", modelCalls()),
                Map.entry("model_time_ms", modelCalls.stream().mapToLong(c -> c.endMs() - c.startMs()).sum()),
                Map.entry("input_tokens", modelCalls.stream().filter(c -> c.inputTokens() != null)
                        .mapToInt(ModelCall::inputTokens).sum()),
                Map.entry("output_tokens", modelCalls.stream().filter(c -> c.outputTokens() != null)
                        .mapToInt(ModelCall::outputTokens).sum()),
                Map.entry("tool_calls", toolCalls()),
                Map.entry("tool_names", toolCalls.stream().map(ToolCall::tool).distinct().toList()),
                Map.entry("derived_facts", derivedFacts()),
                Map.entry("first_token_ms", firstTokenMs()),
                Map.entry("total_ms", totalMs()));
    }
}
