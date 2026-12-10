package com.bank.wealth.mcp;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.server.transport.WebMvcStreamableServerTransportProvider;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * 依赖连通性探针，仅用于确认 MCP SDK 服务端 API 可用，默认不生效（未标注 @Configuration）。
 * 正式的服务端装配见 {@code com.bank.wealth.mcp.config.McpServerConfig}。
 */
class McpProbeConfig {
    @Bean
    WebMvcStreamableServerTransportProvider transportProvider() {
        return WebMvcStreamableServerTransportProvider.builder().mcpEndpoint("/mcp").build();
    }

    @Bean
    RouterFunction<ServerResponse> mcpRoutes(WebMvcStreamableServerTransportProvider p) {
        return p.getRouterFunction();
    }

    @Bean
    McpSyncServer mcpSyncServer(WebMvcStreamableServerTransportProvider p) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("probe")
                .description("probe")
                .inputSchema(new McpSchema.JsonSchema("object", java.util.Map.of(), java.util.List.of(), false, null, null))
                .build();
        return McpServer.sync(p)
                .serverInfo("wealth-mcp", "1.0.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(new McpServerFeatures.SyncToolSpecification(
                        tool,
                        (exchange, args) -> new McpSchema.CallToolResult(
                                List.of(new McpSchema.TextContent("ok")), false)))
                .build();
    }
}
