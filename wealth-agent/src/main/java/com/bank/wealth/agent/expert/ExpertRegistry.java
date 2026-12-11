package com.bank.wealth.agent.expert;

import io.agentscope.core.tool.mcp.McpClientWrapper;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.model.Model;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 子智能体注册表，按架构图分两类：业务子智能体（产品洞察、资产配置，经 MCP 取产品、客户、持仓等业务数据）
 * 和咨询子智能体（知识咨询，检索知识库与行情），外加未识别意图时的通用接待。
 * 每个子智能体绑定一个技能（技能库中同名的 SKILL.md），技能内容决定它的作业流程与口径。
 * 登记名与意图矩阵里的 agent 名称一致。
 */
public final class ExpertRegistry {
    /** 子智能体名 -> 技能名。技能库目录下必须存在同名子目录。 */
    public static final Map<String, String> SKILL_OF = Map.of(
            "product", "product-insight",
            "allocation", "allocation-advisor",
            "consult", "knowledge-consult");

    /** 咨询子智能体可用的工具：只检索知识库和查询行情，不查询客户、产品等业务数据。 */
    private static final java.util.Set<String> CONSULT_TOOLS = java.util.Set.of("kb_search_research", "research_report_get",
            "kb_search_products", "market_get_trend", "market_get_quotes");

    public static final String BASE_PROMPT = """
            你是一家银行的财富管理智能助手，服务对象是理财经理和客户。请严格遵守：
            1. 只依据工具返回的数据回答。数字、日期、名称必须来自工具结果，不得凭记忆或推测补充；工具未返回的信息明确说明“暂无数据”。
            2. 涉及产品、客户、行情、资讯的问题，先调用对应工具再回答；不要跳过工具直接作答。
            3. 金额单位为人民币元，比例与收益率为百分数；直接使用工具已计算好的结果，不要自行加总或换算。
            4. 引用资讯或研究材料时标注来源（标题、媒体、日期），并区分事实与观点。
            5. 不承诺或保证收益，不预测具体点位、价格或净值，不替客户做出买卖决定，不代客操作。
            6. 客户持仓属于个人金融信息，只在问题明确给出客户编号时查询，不得向第三方提供明细。
            7. 回答使用中文，结构清晰，先给结论再给依据；数据存在缺失或不完整时在结论中明确说明。
            8. 不要在回答中描述执行过程，例如“已加载技能”“已调用工具”“按流程”，直接给出内容。
            """;

    private static final String ROLE_PROMPT = """
            你的岗位职责：
            %s
            开始回答前，先加载技能 %s（调用 load_skill_through_path），按技能中的流程和口径作业。
            """;

    private static final Map<String, String> ROLES = Map.of(
            "product", "作为业务子智能体，解答基金、银行理财、保险产品的信息问题：档案、费率、净值表现、条款、底层持仓，以及多产品对比与条件筛选。",
            "allocation", "作为业务子智能体，面向客户做持仓诊断、适当性匹配、资产配置建议与产品筛选推荐，用四笔钱框架组织建议，目标不可行时如实说明。",
            "consult", "作为咨询子智能体，基于知识库中的资讯与研报解读市场事件、宏观政策、行业与主题，查询行情走势，形成有依据的分析并标注引用来源；知识库中没有相关材料时如实说明。");

    private final Map<String, Expert> experts = new LinkedHashMap<>();
    private final String mode;

    public ExpertRegistry(String mode) {
        this.mode = mode;
    }

    public static ExpertRegistry offline(McpClientWrapper client) {
        ExpertRegistry r = new ExpertRegistry("offline");
        OfflineExpert offline = new OfflineExpert(client);
        for (String a : List.of("product-insight", "allocation-advisor", "knowledge-consult", "general")) {
            r.experts.put(a, offline);
        }
        return r;
    }

    public static ExpertRegistry llm(Model model, java.util.function.Function<String, McpClientWrapper> connect,
            AgentSkillRepository skills, int maxIters, long timeoutSeconds) {
        return llm(model, connect, skills, maxIters, timeoutSeconds, com.bank.wealth.agent.config.RateLimitRetry.NONE);
    }

    /** @param retry 模型接口限流时的等待与重试策略，传入每个子智能体 */
    public static ExpertRegistry llm(Model model, java.util.function.Function<String, McpClientWrapper> connect,
            AgentSkillRepository skills, int maxIters, long timeoutSeconds,
            com.bank.wealth.agent.config.RateLimitRetry retry) {
        ExpertRegistry r = new ExpertRegistry("llm");
        // 登记名必须与意图矩阵里的 agent 名称（即技能名）一致；名称对不上时会落到通用接待，模型不会被调用。
        for (String key : List.of("product", "allocation", "consult")) {
            String skill = SKILL_OF.get(key);
            String prompt = BASE_PROMPT + "\n" + String.format(ROLE_PROMPT, ROLES.get(key), skill);
            r.experts.put(skill, new LlmExpert(skill, skill, prompt, model, connect.apply(key), skills, maxIters,
                    timeoutSeconds, "consult".equals(key) ? CONSULT_TOOLS : null, retry));
        }
        r.experts.put("general", new OfflineExpert(connect.apply("general")));
        return r;
    }

    public Expert get(String agent) {
        return experts.getOrDefault(agent, experts.get("general"));
    }

    public String mode() {
        return mode;
    }

    public List<String> agents() {
        return List.copyOf(experts.keySet());
    }
}
