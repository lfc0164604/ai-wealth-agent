package com.bank.wealth.mcp.config;

import com.bank.wealth.mcp.audit.CallAuditLog;
import com.bank.wealth.mcp.core.McpToolRegistry;
import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.data.MockDataRepository;
import com.bank.wealth.mcp.search.EmbeddingClient;
import com.bank.wealth.mcp.search.HybridIndex;
import com.bank.wealth.mcp.tools.CustomerTools;
import com.bank.wealth.mcp.tools.KnowledgeTools;
import com.bank.wealth.mcp.tools.MarketTools;
import com.bank.wealth.mcp.tools.ProductTools;
import com.bank.wealth.mcp.tools.ScreeningTools;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.server.transport.WebMvcStreamableServerTransportProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
public class McpServerConfig {
    private static final Logger log = LoggerFactory.getLogger(McpServerConfig.class);

    @Bean
    public MockDataRepository mockDataRepository(WealthMcpProperties props) throws Exception {
        MockDataRepository repo = new MockDataRepository(props.dataPath());
        log.info("MCP 测试数据已加载: products={}, customers={}, holdings={}, news={}, reports={}",
                repo.products().size(), repo.customerIds().size(), repo.customerIds().stream()
                        .mapToInt(id -> repo.holdings(id).size()).sum(),
                repo.news().size(), repo.reports().size());
        return repo;
    }

    @Bean
    public CallAuditLog callAuditLog(WealthMcpProperties props) throws Exception {
        Path db = props.auditDbPath();
        Files.createDirectories(db.getParent());
        return new CallAuditLog("jdbc:sqlite:" + db);
    }

    @Bean
    public WebMvcStreamableServerTransportProvider mcpTransportProvider() {
        return WebMvcStreamableServerTransportProvider.builder().mcpEndpoint("/mcp").build();
    }

    @Bean
    public RouterFunction<ServerResponse> mcpRoutes(WebMvcStreamableServerTransportProvider p) {
        return p.getRouterFunction();
    }

    /** 知识库检索：填写了嵌入模型密钥时做关键词 + 向量混合检索，否则只做关键词检索。 */
    @Bean
    public KnowledgeTools knowledgeTools(WealthMcpProperties props, MockDataRepository repo) {
        WealthMcpProperties.Knowledge k = props.getKnowledge();
        WealthMcpProperties.Knowledge.Embedding e = k.getEmbedding();
        HybridIndex.Settings settings = null;
        HybridIndex.Settings researchSettings = null;
        if (e.getApiKey() != null && !e.getApiKey().isBlank()) {
            EmbeddingClient client =
                    new EmbeddingClient(e.getBaseUrl(), e.getApiKey(), e.getModel(), e.getDimensions(),
                            (int) e.getTimeoutSeconds());
            settings = new HybridIndex.Settings(client, props.vectorCachePath(), e.getModel() + ":" + e.getDimensions(),
                    k.getBm25Weight(), k.getVectorWeight(), k.getProductMinVectorScore(), k.getMinBm25Score(),
                    k.getStrongBm25Score());
            researchSettings = new HybridIndex.Settings(client, props.vectorCachePath(),
                    e.getModel() + ":" + e.getDimensions(), k.getBm25Weight(), k.getVectorWeight(),
                    k.getResearchMinVectorScore(), k.getMinBm25Score(), k.getStrongBm25Score());
        }
        return new KnowledgeTools(repo, settings, researchSettings);
    }

    @Bean
    public McpSyncServer mcpSyncServer(WealthMcpProperties props, WebMvcStreamableServerTransportProvider transport,
            MockDataRepository repo, CallAuditLog audit, KnowledgeTools knowledge) {
        List<ToolSupport.Definition> defs = new ArrayList<>();
        defs.addAll(new ProductTools(repo).definitions());
        defs.addAll(new CustomerTools(repo).definitions());
        defs.addAll(new ScreeningTools(repo).definitions());
        defs.addAll(new MarketTools(repo).definitions());
        defs.addAll(knowledge.definitions());
        McpSyncServer server = McpServer.sync(transport)
                .serverInfo(props.getServerName(), props.getServerVersion())
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(McpToolRegistry.build(defs, audit).toArray(McpServerFeatures.SyncToolSpecification[]::new))
                .build();
        log.info("MCP 服务已注册 {} 个工具: {}", defs.size(), defs.stream().map(ToolSupport.Definition::name).toList());
        return server;
    }

    @Bean
    public RouterFunction<ServerResponse> adminRoutes(CallAuditLog audit) {
        return org.springframework.web.servlet.function.RouterFunctions.route()
                .GET("/admin/mcp/calls", req -> ServerResponse.ok().body(Map.of("calls",
                        audit.recent(Integer.parseInt(req.param("limit").orElse("100"))))))
                .build();
    }
}
