package com.bank.wealth.agent.expert;

import com.bank.wealth.agent.trace.TraceCollector;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionRule;
import io.agentscope.core.skill.SkillFilter;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 大模型通道：一个专家 = 一个 ReActAgent + 一份技能 + 一条 MCP 连接。
 * 技能通过 SkillFilter 固定为该专家专属技能，模型加载技能、选择工具、组织回答的全过程写入调用链。
 */
public final class LlmExpert implements Expert {
    private final String name;
    private final String skillId;
    private final ReActAgent agent;
    private final long timeoutSeconds;

    /**
     * @param allowedTools 该子智能体可调用的 MCP 工具名；为空表示连接上的工具全部可用
     */
    public LlmExpert(String name, String skillId, String sysPrompt, Model model, McpClientWrapper client,
            AgentSkillRepository skillRepo, int maxIters, long timeoutSeconds, java.util.Set<String> allowedTools) {
        this.name = name;
        this.skillId = skillId;
        this.timeoutSeconds = timeoutSeconds;
        Toolkit toolkit = new Toolkit();
        toolkit.registerMcpClient(client).block(Duration.ofSeconds(30));
        this.agent = ReActAgent.builder()
                .name(name)
                .description(name)
                .sysPrompt(sysPrompt)
                .model(model)
                .toolkit(toolkit)
                // 框架默认在调用 MCP 工具前要求人工确认；本服务的 MCP 工具全部是只读查询，
                // 按工具名逐个放行，白名单之外的工具仍会走确认流程。
                .permissionContext(allowReadOnlyTools(client, allowedTools))
                .maxIters(maxIters)
                .skillRepository(skillRepo)
                .skillFilter(SkillFilter.only(skillId))
                .build();
    }

    /** 只读工具白名单：MCP 连接上登记的工具（限定 allowedTools 时只放行其中的），加上框架自带的技能加载工具。 */
    private static PermissionContextState allowReadOnlyTools(McpClientWrapper client, java.util.Set<String> allowedTools) {
        PermissionContextState.Builder b = PermissionContextState.builder();
        try {
            for (var t : client.listTools().block(Duration.ofSeconds(30))) {
                if (allowedTools != null && !allowedTools.contains(t.name())) {
                    continue;
                }
                b.addAllowRule(t.name(), new PermissionRule(t.name(), null, PermissionBehavior.ALLOW, "wealth-readonly"));
            }
        } catch (Exception e) {
            throw new IllegalStateException("读取 MCP 工具清单失败", e);
        }
        String skillTool = "load_skill_through_path";
        b.addAllowRule(skillTool, new PermissionRule(skillTool, null, PermissionBehavior.ALLOW, "wealth-readonly"));
        return b.build();
    }

    /** OpenAI 兼容协议的模型接入，地址、密钥、模型名均来自配置。 */
    public static Model model(String baseUrl, String apiKey, String modelName, Double temperature, Integer maxTokens,
            long timeoutSeconds, int maxAttempts) {
        return OpenAIChatModel.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .modelName(modelName)
                .stream(true)
                .generateOptions(GenerateOptions.builder()
                        .temperature(temperature)
                        .maxTokens(maxTokens)
                        .executionConfig(ExecutionConfig.builder()
                                .timeout(Duration.ofSeconds(timeoutSeconds))
                                .maxAttempts(maxAttempts)
                                .build())
                        .build())
                .build();
    }

    @Override
    public Output answer(Request req, TraceCollector trace, Consumer<String> onDelta) {
        trace.enterAgent(name);
        RuntimeContext ctx = RuntimeContext.builder().sessionId(UUID.randomUUID().toString()).userId("wealth").build();
        StringBuilder streamed = new StringBuilder();
        AtomicReference<Msg> result = new AtomicReference<>();
        List<Msg> msgs = List.of(Msg.builder().role(MsgRole.USER).textContent(buildPrompt(req)).build());
        agent.streamEvents(msgs, ctx)
                .doOnNext(e -> {
                    trace.onEvent(name, e);
                    if (e instanceof TextBlockDeltaEvent d) {
                        streamed.append(d.getDelta());
                        emit(d.getDelta(), onDelta);
                    } else if (e instanceof AgentResultEvent r) {
                        result.set(r.getResult());
                    }
                })
                .blockLast(Duration.ofSeconds(timeoutSeconds));
        agent.clearContext(ctx);
        Msg m = result.get();
        String text = m == null ? streamed.toString().trim() : m.getTextContent();
        return new Output(text, List.of(), "llm");
    }

    /** 问题之外的上下文（客户、产品、槽位、上文）以结构化说明附在问题前，避免模型混淆指令与数据。 */
    static String buildPrompt(Request r) {
        StringBuilder sb = new StringBuilder();
        if (r.dialogueContext() != null && !r.dialogueContext().isBlank()) {
            sb.append("<dialogue_context>\n").append(r.dialogueContext()).append("\n</dialogue_context>\n");
        }
        StringBuilder facts = new StringBuilder();
        if (r.customerId() != null) {
            facts.append("customer_id=").append(r.customerId()).append('\n');
        }
        if (r.products() != null && !r.products().isEmpty()) {
            facts.append("products=").append(String.join(" | ", r.products())).append('\n');
        }
        if (r.slots() != null && !r.slots().isEmpty()) {
            facts.append("slots=").append(r.slots()).append('\n');
        }
        if (facts.length() > 0) {
            sb.append("<known_facts>\n").append(facts).append("</known_facts>\n");
        }
        sb.append("<question>\n").append(r.question()).append("\n</question>");
        return sb.toString();
    }
}
