package com.bank.wealth.agent.expert;

import com.bank.wealth.agent.config.AgentProperties;
import com.bank.wealth.agent.guard.ComplianceGuard;
import com.bank.wealth.agent.mcp.McpToolGateway;
import com.bank.wealth.agent.rule.RuleConfig;
import com.bank.wealth.agent.skill.SkillLibraries;
import com.bank.wealth.agent.trace.TraceCollector;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.model.Model;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 大模型通道的桩测试：本机没有可用的模型密钥，用本地 HTTP 服务模拟 OpenAI 兼容的流式接口，
 * 按“加载技能 -> 调用费率工具 -> 组织回答”的固定脚本应答，验证 ReActAgent、技能加载、
 * MCP 工具调用、流式输出与调用链记录能够真正串起来。
 * 依赖运行中的 MCP 服务（地址取自 application.yml），服务未启动时跳过。
 */
class LlmChannelStubTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PRODUCT = "广发沪深300ETF联接A";
    private static final String SKILL_TOOL = "load_skill_through_path";
    private static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();
    private static HttpServer server;
    private static String baseUrl;
    private static String MCP_URL;
    private static String SKILL_DIR;

    @BeforeAll
    static void startStub() throws IOException {
        URL mcp = new URL(AgentProperties.fromApplicationYml().getMcpUrl());
        // 测试的工作目录是模块目录，技能目录按与 AgentStack 相同的规则解析
        MCP_URL = mcp.toString();
        SKILL_DIR = AgentProperties.resolve(new AgentProperties().getSkillDir()).toString();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(mcp.getHost(), mcp.getPort()), 2000);
        } catch (IOException e) {
            Assumptions.assumeTrue(false, "MCP 服务未启动（" + MCP_URL + "），跳过大模型通道桩测试");
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            JsonNode body = JSON.readTree(exchange.getRequestBody());
            REQUESTS.add(body);
            byte[] out = respond(body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stopStub() throws IOException {
        if (server != null) {
            server.stop(0);
            // 保留请求报文，便于核对智能体实际发给模型的内容
            Path dump = Path.of("target", "llm-stub-requests.log");
            Files.createDirectories(dump.getParent());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < REQUESTS.size(); i++) {
                sb.append("===== request ").append(i + 1).append(" =====\n")
                        .append(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(REQUESTS.get(i))).append('\n');
            }
            Files.writeString(dump, sb.toString(), StandardCharsets.UTF_8);
        }
    }

    /** 桩模型的应答脚本：按对话历史判断走到了哪一步。 */
    private static String respond(JsonNode body) throws IOException {
        List<JsonNode> messages = toList(body.path("messages"));
        String calledSkill = called(messages, SKILL_TOOL);
        String calledTool = called(messages, "product_get_fees");
        boolean hasSkillTool = toolNames(body).contains(SKILL_TOOL);
        if (hasSkillTool && calledSkill == null) {
            // 技能标识由智能体渲染在系统提示的 <skill-id> 中，这里按同样方式取出，避免写死
            // 提示里另有一行示例 skill-id，真正的技能标识在 <available_skills> 块内
            Matcher sm = Pattern.compile("<available_skills>(?s).*?<skill-id>([^<]+)</skill-id>")
                    .matcher(messages.get(0).path("content").asText());
            String skillId = sm.find() ? sm.group(1) : "product-insight_wealth-skills";
            return toolCall("call_skill", SKILL_TOOL,
                    "{\"skillId\":\"" + skillId + "\",\"path\":\"SKILL.md\"}", "tool_calls");
        }
        if (calledTool == null) {
            return toolCall("call_fee", "product_get_fees", "{\"product\":\"" + PRODUCT + "\"}", "tool_calls");
        }
        return content("广发沪深300ETF联接A 的管理费为 " + feeFrom(messages) + "（桩模型回答，依据费率工具返回）。");
    }

    /** 从工具返回中找出管理费，验证最终回答确实建立在工具结果之上。 */
    private static String feeFrom(List<JsonNode> messages) {
        for (JsonNode m : messages) {
            if ("tool".equals(m.path("role").asText())) {
                // 工具结果以 JSON 文本回传，引号前可能带转义反斜杠
                Matcher mm = Pattern.compile("\\\\*\"management\\\\*\"\\s*:\\s*([\\d.]+)").matcher(m.path("content").asText());
                if (mm.find()) {
                    return mm.group(1) + "%";
                }
            }
        }
        return "见工具返回";
    }

    /** 历史里已经发起过的指定工具调用；没有则返回 null。 */
    private static String called(List<JsonNode> messages, String tool) {
        for (JsonNode m : messages) {
            for (JsonNode c : m.path("tool_calls")) {
                if (tool.equals(c.path("function").path("name").asText())) {
                    return c.path("id").asText();
                }
            }
        }
        return null;
    }

    private static List<String> toolNames(JsonNode body) {
        List<String> out = new ArrayList<>();
        for (JsonNode t : body.path("tools")) {
            out.add(t.path("function").path("name").asText());
        }
        return out;
    }

    private static String toolCall(String id, String name, String args, String finish) throws IOException {
        // arguments 本身是 JSON 字符串，需再转义一层
        String argsJson = JSON.writeValueAsString(args);
        return chunk("{\"role\":\"assistant\",\"content\":\"\"}", null)
                + chunk("{\"tool_calls\":[{\"index\":0,\"id\":\"" + id + "\",\"type\":\"function\",\"function\":{\"name\":\""
                        + name + "\",\"arguments\":" + argsJson + "}}]}", null)
                + chunk("{}", finish);
    }

    private static String content(String text) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i += 4) {
            sb.append(chunk("{\"content\":" + JSON.writeValueAsString(text.substring(i, Math.min(text.length(), i + 4)))
                    + "}", null));
        }
        return sb.append(chunk("{}", "stop")).toString();
    }

    private static String chunk(String delta, String finish) {
        return "data: {\"id\":\"chatcmpl-stub\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"stub\","
                + "\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":"
                + (finish == null ? "null" : "\"" + finish + "\"") + "}]}\n\n";
    }

    private static List<JsonNode> toList(JsonNode array) {
        List<JsonNode> out = new ArrayList<>();
        for (Iterator<JsonNode> it = array.elements(); it.hasNext();) {
            out.add(it.next());
        }
        return out;
    }

    @Test
    void reactAgent_loads_skill_calls_tool_and_streams_answer() throws Exception {
        McpToolGateway gateway = new McpToolGateway(MCP_URL);
        LlmExpert expert = new LlmExpert("product", "product-insight", ExpertRegistry.BASE_PROMPT,
                // 模型基地址原样使用，不自动补 /v1，接入时需写完整到版本路径
                LlmExpert.model(baseUrl + "/v1", "stub-key", "stub-model", 0.1, 512, 60, 1), gateway.connect(),
                SkillLibraries.open(SKILL_DIR), 8, 60, null);
        TraceCollector trace = new TraceCollector("trace-stub");
        StringBuilder deltas = new StringBuilder();

        Expert.Output out = expert.answer(new Expert.Request(PRODUCT + "的管理费是多少？", null, null, List.of(PRODUCT),
                null, null), trace, deltas::append);

        String diag = "\n回答：" + out.text() + "\n增量：" + deltas + "\n调用链：" + trace.toMap() + "\n模型请求次数：" + REQUESTS.size();
        assertTrue(out.text().contains("桩模型"), diag);
        assertTrue(out.text().contains("管理费"), diag);
        // 最终回答里的费率必须取自工具返回，而不是桩模型凭空写出的
        assertTrue(out.text().matches("(?s).*管理费为 \\d+(\\.\\d+)?%.*"), "回答中未带工具返回的费率数值：" + diag);
        assertFalse(trace.skillsLoaded().isEmpty(), "技能未加载：" + diag);
        assertEquals("SUCCESS", trace.skillsLoaded().get(0).state(), diag);
        assertTrue(trace.toolCalls().stream().anyMatch(c -> "product_get_fees".equals(c.tool())
                && "SUCCESS".equals(c.state())), "未成功调用费率工具：" + diag);
        assertTrue(trace.modelCalls().size() >= 2, "模型调用次数不足：" + diag);
        assertEquals(out.text(), deltas.toString(), "流式增量拼接后应与最终回答一致");
        // 工具返回由事件流登记为数字依据：回答里取自工具的费率不应被记为无依据数字
        assertTrue(trace.evidence().contains("management"), "工具返回未登记为数字依据：" + diag);
        ComplianceGuard guard = new ComplianceGuard(RuleConfig.compile(RuleConfig.loadCompliance()));
        assertTrue(guard.ungroundedNumbers(out.text(), PRODUCT + "的管理费是多少？", trace.evidence()).isEmpty(),
                "取自工具的费率被记为无依据数字：" + diag);
    }
}
