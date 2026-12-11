package com.bank.wealth.mcp.core;

import com.bank.wealth.mcp.audit.CallAuditLog;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 把 {@link ToolSupport.Definition} 装配为 MCP 工具规范，并统一做异常兜底与调用留痕。 */
public final class McpToolRegistry {
    private static final Logger log = LoggerFactory.getLogger(McpToolRegistry.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private McpToolRegistry() {}

    public static List<McpServerFeatures.SyncToolSpecification> build(List<ToolSupport.Definition> defs,
            CallAuditLog audit) {
        List<McpServerFeatures.SyncToolSpecification> specs = new ArrayList<>();
        for (ToolSupport.Definition d : defs) {
            McpSchema.Tool tool = McpSchema.Tool.builder()
                    .name(d.name())
                    .description(d.description())
                    .inputSchema(new McpSchema.JsonSchema("object", d.properties(), d.required(), false, null, null))
                    .build();
            specs.add(new McpServerFeatures.SyncToolSpecification(tool, (exchange, args) -> {
                long t0 = System.nanoTime();
                String status = "ok";
                String summary = null;
                try {
                    Object result = d.handler().handle(args == null ? Map.of() : args);
                    String json = toJson(Map.of("result", result));
                    summary = json.length() > 600 ? json.substring(0, 600) : json;
                    List<McpSchema.Content> content = List.of(new McpSchema.TextContent(toJson(result)));
                    return new McpSchema.CallToolResult(content, false);
                } catch (ToolSupport.ToolError e) {
                    status = e.code;
                    summary = e.getMessage();
                    List<McpSchema.Content> content = List.of(new McpSchema.TextContent(
                            toJson(ToolSupport.error(e.code, e.getMessage()))));
                    return new McpSchema.CallToolResult(content, true);
                } catch (RuntimeException e) {
                    status = "internal_error";
                    summary = String.valueOf(e);
                    log.error("工具 {} 执行失败", d.name(), e);
                    List<McpSchema.Content> content = List.of(new McpSchema.TextContent(
                            toJson(ToolSupport.error("internal_error", "服务内部错误，请稍后重试"))));
                    return new McpSchema.CallToolResult(content, true);
                } finally {
                    long ms = (System.nanoTime() - t0) / 1_000_000;
                    audit.record(null, d.name(), toJson(args), status, ms, summary);
                    if ("ok".equals(status)) {
                        log.info("工具调用 {} 参数={} -> 成功，耗时 {}ms", d.name(), toJson(args), ms);
                    } else {
                        log.warn("工具调用 {} 参数={} -> 失败（{}）：{}", d.name(), toJson(args), status, summary);
                    }
                }
            }));
        }
        return specs;
    }

    static String toJson(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
