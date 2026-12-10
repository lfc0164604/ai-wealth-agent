package com.bank.wealth.agent.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 连接与直调入口。大模型通道把连接交给智能体工具箱，由模型选择工具；
 * 规则基线通道和评测用例通过 call 直接调用同一批工具，两条通道访问的是同一个 MCP 服务。
 */
public final class McpToolGateway implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final String url;
    private final List<McpClientWrapper> opened = new java.util.concurrent.CopyOnWriteArrayList<>();

    public McpToolGateway(String url) {
        this.url = url;
    }

    public String url() {
        return url;
    }

    /** 建立一条连接并完成初始化；连接随网关关闭统一释放。 */
    public synchronized McpClientWrapper connect() {
        McpClientWrapper client = McpClientBuilder.create("wealth_mcp")
                .streamableHttpTransport(url)
                .timeout(Duration.ofSeconds(60))
                .initializationTimeout(Duration.ofSeconds(15))
                .buildSync();
        client.initialize().block(Duration.ofSeconds(20));
        opened.add(client);
        return client;
    }

    /** 按名称调用工具，返回解析后的结构化结果；工具报错时抛出异常并带上错误码。 */
    public static Map<String, Object> call(McpClientWrapper client, String tool, Map<String, Object> args) {
        McpSchema.CallToolResult r = client.callTool(tool, args).block(Duration.ofSeconds(60));
        if (r == null) {
            throw new ToolFailure("empty_result", tool + " 未返回结果");
        }
        String text = r.content() == null ? "" : r.content().stream()
                .filter(c -> c instanceof McpSchema.TextContent)
                .map(c -> ((McpSchema.TextContent) c).text())
                .reduce((a, b) -> a + "\n" + b).orElse("");
        if (Boolean.TRUE.equals(r.isError())) {
            throw new ToolFailure("tool_error", text);
        }
        try {
            Map<String, Object> m = MAPPER.readValue(text, new TypeReference<LinkedHashMap<String, Object>>() {});
            m.put("_raw", text);
            return m;
        } catch (Exception e) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("text", text);
            m.put("_raw", text);
            return m;
        }
    }

    public static String toJson(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    public List<String> toolNames(McpClientWrapper client) {
        return client.listTools().block(Duration.ofSeconds(20)).stream()
                .map(McpSchema.Tool::name).sorted().toList();
    }

    @Override
    public void close() {
        for (McpClientWrapper c : opened) {
            try {
                c.close();
            } catch (RuntimeException ignored) {
                // 关闭阶段的异常不影响已完成的问答
            }
        }
        opened.clear();
    }

    public static final class ToolFailure extends RuntimeException {
        private final String code;

        public ToolFailure(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
