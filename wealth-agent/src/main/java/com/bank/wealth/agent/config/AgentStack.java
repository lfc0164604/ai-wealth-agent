package com.bank.wealth.agent.config;

import com.bank.wealth.agent.expert.ExpertRegistry;
import com.bank.wealth.agent.intent.IntentRouter;
import com.bank.wealth.agent.intent.LlmRouterJudge;
import com.bank.wealth.agent.intent.ProductLexicon;
import com.bank.wealth.agent.mcp.McpToolGateway;
import com.bank.wealth.agent.orchestrator.Orchestrator;
import com.bank.wealth.agent.rule.RuleConfig;
import com.bank.wealth.agent.session.LlmSessionSummarizer;
import com.bank.wealth.agent.session.SessionPersistence;
import com.bank.wealth.agent.session.SessionStore;
import com.bank.wealth.agent.skill.SkillLibraries;
import com.bank.wealth.agent.slot.SlotFiller;
import com.bank.wealth.agent.trace.RunRecordStore;
import io.agentscope.core.model.Model;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 智能体运行时的装配入口：把规则、技能、MCP 连接、模型、存储组装成一个可用的编排器。
 * 对外服务与评测程序共用同一套装配，保证“评测的就是上线的”。
 */
public final class AgentStack implements AutoCloseable {
    private final AgentProperties props;
    private final McpToolGateway gateway;
    private final ExpertRegistry experts;
    private final Orchestrator orchestrator;
    private final RunRecordStore records;
    private final IntentRouter router;
    private final AgentSkillRepository skills;
    private final String mode;

    private AgentStack(AgentProperties props) {
        this.props = props;
        // 路径按配置文件解析（规则见 AgentProperties.resolve）。
        // 加载不到产品时直接终止启动，而不是带着空词典对外服务。
        Path dataDir = AgentProperties.resolve(props.getDataDir());
        ProductLexicon lexicon = ProductLexicon.load(dataDir.resolve("products.json"), dataDir.resolve("products_auto.json"));
        if (lexicon.isEmpty()) {
            throw new IllegalStateException("产品词典为空：" + dataDir.toAbsolutePath() + " 下没有可用的 products.json，"
                    + "请检查 wealth.agent.data-dir 配置与启动时的工作目录");
        }
        this.skills = SkillLibraries.open(AgentProperties.resolve(props.getSkillDir()).toString());
        this.gateway = new McpToolGateway(props.getMcpUrl());
        RuleConfig.CompiledCompliance compliance = RuleConfig.compile(RuleConfig.loadCompliance());
        this.records = new RunRecordStore("jdbc:sqlite:" + AgentProperties.resolve(props.getRecordDb()));
        this.mode = props.llmEnabled() ? "llm" : "offline";
        if ("llm".equals(mode)) {
            AgentProperties.Model m = props.getModel();
            RateLimitRetry retry = RateLimitRetry.from(m);
            Model model = com.bank.wealth.agent.expert.LlmExpert.model(m.getBaseUrl(), m.getApiKey(), m.getName(),
                    m.getTemperature(), m.getMaxTokens(), m.getTimeoutSeconds(), m.getMaxAttempts(), retry);
            // 整次回答的总时限按限流等待时间放宽
            this.experts = ExpertRegistry.llm(model, a -> gateway.connect(), skills, props.getMaxIters(),
                    props.getLlmTimeoutSeconds() + retry.maxWaitSeconds(), retry);
        } else {
            this.experts = ExpertRegistry.offline(gateway.connect());
        }
        this.router = new IntentRouter(RuleConfig.loadMatrix(), lexicon);
        // 配置了模型时，规则把握不准的问题交给模型判断意图；红线始终由规则判定
        LlmRouterJudge judge = null;
        if ("llm".equals(mode) && props.isRouteJudge()) {
            AgentProperties.Model m = props.getModel();
            judge = new LlmRouterJudge(m.getBaseUrl(), m.getApiKey(), m.getName(), m.getTimeoutSeconds(),
                    RateLimitRetry.from(m));
        }
        // 配置了模型时，长对话中超出保留范围的轮次由模型整理成摘要
        LlmSessionSummarizer summarizer = null;
        if ("llm".equals(mode) && props.isSessionSummary()) {
            AgentProperties.Model m = props.getModel();
            summarizer = new LlmSessionSummarizer(m.getBaseUrl(), m.getApiKey(), m.getName(), m.getTimeoutSeconds(),
                    RateLimitRetry.from(m));
        }
        // 会话状态与执行记录保存在同一个库，服务重启后恢复
        String jdbcUrl = "jdbc:sqlite:" + AgentProperties.resolve(props.getRecordDb());
        this.orchestrator = new Orchestrator(router, compliance, new SlotFiller(),
                new SessionStore(props.getSessionTtlSeconds(), new SessionPersistence(jdbcUrl)),
                experts, records, props.getHistoryTurns(), judge, summarizer);
    }

    public static AgentStack open(AgentProperties props) {
        Path db = AgentProperties.resolve(props.getRecordDb());
        if (db.getParent() != null) {
            try {
                Files.createDirectories(db.getParent());
            } catch (java.io.IOException e) {
                throw new IllegalStateException("无法创建执行记录库目录: " + db.getParent(), e);
            }
        }
        return new AgentStack(props);
    }

    public Orchestrator orchestrator() {
        return orchestrator;
    }

    public IntentRouter router() {
        return router;
    }

    public RunRecordStore records() {
        return records;
    }

    public ExpertRegistry experts() {
        return experts;
    }

    public AgentSkillRepository skills() {
        return skills;
    }

    public String mode() {
        return mode;
    }

    public AgentProperties props() {
        return props;
    }

    @Override
    public void close() {
        gateway.close();
    }
}
