package com.bank.wealth.agent.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.ClassPathResource;

/** 运行参数，全部来自 application.yml；路径为相对路径时，相对于启动时的工作目录。 */
@ConfigurationProperties(prefix = "wealth.agent")
public class AgentProperties {

    /** auto：配置了模型密钥走大模型，否则走规则基线；也可显式指定 llm 或 offline。 */
    private String mode = "auto";
    private String mcpUrl = "http://127.0.0.1:8081/mcp";
    /** 技能库目录（每个子目录一个 SKILL.md），业务可离线更新后热发布。 */
    private String skillDir = "./skills";
    private String dataDir = "./data";
    private String recordDb = "./data/runtime/agent-runs.db";
    private int sessionTtlSeconds = 1800;
    private int maxIters = 8;
    private int historyTurns = 3;
    private long llmTimeoutSeconds = 120;
    /** 规则把握不准时是否交给大模型判断意图；未配置模型时不生效。 */
    private boolean routeJudge = true;
    /** 长对话中是否把超出保留范围的轮次整理成摘要；未配置模型时不生效。 */
    private boolean sessionSummary = true;
    /** 接口密钥（请求头 X-API-Key）；留空时不校验接口密钥。 */
    private String apiKey = "";
    /** 每个客户端地址每分钟允许的请求数（/api 下的接口都计入）；0 表示不限流。 */
    private int rateLimitPerMinute = 60;
    /** 服务只经由可信网关对外提供时开启：按 X-Forwarded-For 里的客户端地址限流，而不是按网关地址。 */
    private boolean rateLimitTrustForwardedFor = false;
    private Model model = new Model();

    /**
     * 按类路径上的 application.yml 组装参数。评测程序和测试不启动 Spring 容器，
     * 通过这里与服务本身共用同一份配置文件，避免模型地址、路径在多处各写一遍。
     */
    public static AgentProperties fromApplicationYml() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        Properties p = yaml.getObject();
        AgentProperties c = new AgentProperties();
        if (p != null) {
            c.setMcpUrl(p.getProperty("wealth.agent.mcp-url", c.getMcpUrl()));
            c.setSkillDir(p.getProperty("wealth.agent.skill-dir", c.getSkillDir()));
            c.setDataDir(p.getProperty("wealth.agent.data-dir", c.getDataDir()));
            c.setRecordDb(p.getProperty("wealth.agent.record-db", c.getRecordDb()));
            c.setRouteJudge(!"false".equals(p.getProperty("wealth.agent.route-judge", "true")));
            c.setSessionSummary(!"false".equals(p.getProperty("wealth.agent.session-summary", "true")));
            c.getModel().setBaseUrl(p.getProperty("wealth.agent.model.base-url", ""));
            c.getModel().setApiKey(p.getProperty("wealth.agent.model.api-key", ""));
            c.getModel().setName(p.getProperty("wealth.agent.model.name", ""));
        }
        applyEnv(c);
        return c;
    }

    /**
     * 环境变量覆盖：与 Spring Boot 的宽松绑定同名（去掉横线、全大写），设置了的才覆盖配置文件里的值。
     * 服务本身由 Spring 绑定配置，规则相同；这里让评测程序和启动脚本的行为与服务保持一致，
     * 修改模型参数后不必重新打包。变量名见 scripts/start.local.example.ps1。
     */
    private static void applyEnv(AgentProperties c) {
        String v;
        if ((v = env("WEALTH_AGENT_MCPURL")) != null) {
            c.setMcpUrl(v);
        }
        if ((v = env("WEALTH_AGENT_SKILLDIR")) != null) {
            c.setSkillDir(v);
        }
        if ((v = env("WEALTH_AGENT_DATADIR")) != null) {
            c.setDataDir(v);
        }
        if ((v = env("WEALTH_AGENT_RECORDDB")) != null) {
            c.setRecordDb(v);
        }
        if ((v = env("WEALTH_AGENT_ROUTEJUDGE")) != null) {
            c.setRouteJudge(!"false".equalsIgnoreCase(v));
        }
        if ((v = env("WEALTH_AGENT_SESSIONSUMMARY")) != null) {
            c.setSessionSummary(!"false".equalsIgnoreCase(v));
        }
        if ((v = env("WEALTH_AGENT_MODEL_BASEURL")) != null) {
            c.getModel().setBaseUrl(v);
        }
        if ((v = env("WEALTH_AGENT_MODEL_APIKEY")) != null) {
            c.getModel().setApiKey(v);
        }
        if ((v = env("WEALTH_AGENT_MODEL_NAME")) != null) {
            c.getModel().setName(v);
        }
    }

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    /**
     * 解析配置中的路径。相对路径先按启动时的工作目录解析；IDEA、Maven 的工作目录可能是模块目录，
     * 此时若路径的第一级目录只存在于上一级（工程根目录），改按工程根目录解析。
     */
    public static Path resolve(String configured) {
        // 先规范化，去掉 "./" 前缀，否则路径的第一段会解析成 "."
        Path given = Path.of(configured).normalize();
        if (given.isAbsolute()) {
            return given.normalize();
        }
        Path p = given.toAbsolutePath().normalize();
        Path first = given.getName(0).toAbsolutePath();
        if (Files.exists(p) || Files.exists(first)) {
            return p;
        }
        Path projectRoot = Path.of("").toAbsolutePath().getParent();
        if (projectRoot != null && Files.exists(projectRoot.resolve(given.getName(0)))) {
            return projectRoot.resolve(given).normalize();
        }
        return p;
    }

    public static class Model {
        private String baseUrl = "";
        private String apiKey = "";
        private String name = "";
        private Double temperature = 0.1;
        private Integer maxTokens = 2048;
        private long timeoutSeconds = 60;
        private int maxAttempts = 2;
        /** 模型接口限流（HTTP 429）时的重试次数，以及每次重试前等待时间的下限、上限（秒）。 */
        private int rateLimitRetries = 3;
        private long rateLimitMinWaitSeconds = 30;
        private long rateLimitMaxWaitSeconds = 60;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Double getTemperature() {
            return temperature;
        }

        public void setTemperature(Double temperature) {
            this.temperature = temperature;
        }

        public Integer getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
        }

        public long getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(long timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public int getRateLimitRetries() {
            return rateLimitRetries;
        }

        public void setRateLimitRetries(int rateLimitRetries) {
            this.rateLimitRetries = rateLimitRetries;
        }

        public long getRateLimitMinWaitSeconds() {
            return rateLimitMinWaitSeconds;
        }

        public void setRateLimitMinWaitSeconds(long rateLimitMinWaitSeconds) {
            this.rateLimitMinWaitSeconds = rateLimitMinWaitSeconds;
        }

        public long getRateLimitMaxWaitSeconds() {
            return rateLimitMaxWaitSeconds;
        }

        public void setRateLimitMaxWaitSeconds(long rateLimitMaxWaitSeconds) {
            this.rateLimitMaxWaitSeconds = rateLimitMaxWaitSeconds;
        }
    }

    public boolean llmEnabled() {
        return "llm".equals(mode) || ("auto".equals(mode) && !model.apiKey.isBlank() && !model.name.isBlank());
    }

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getMcpUrl() {
        return mcpUrl;
    }

    public void setMcpUrl(String mcpUrl) {
        this.mcpUrl = mcpUrl;
    }

    public String getSkillDir() {
        return skillDir;
    }

    public void setSkillDir(String skillDir) {
        this.skillDir = skillDir;
    }

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public String getRecordDb() {
        return recordDb;
    }

    public void setRecordDb(String recordDb) {
        this.recordDb = recordDb;
    }

    public int getSessionTtlSeconds() {
        return sessionTtlSeconds;
    }

    public void setSessionTtlSeconds(int sessionTtlSeconds) {
        this.sessionTtlSeconds = sessionTtlSeconds;
    }

    public int getMaxIters() {
        return maxIters;
    }

    public void setMaxIters(int maxIters) {
        this.maxIters = maxIters;
    }

    public int getHistoryTurns() {
        return historyTurns;
    }

    public void setHistoryTurns(int historyTurns) {
        this.historyTurns = historyTurns;
    }

    public long getLlmTimeoutSeconds() {
        return llmTimeoutSeconds;
    }

    public void setLlmTimeoutSeconds(long llmTimeoutSeconds) {
        this.llmTimeoutSeconds = llmTimeoutSeconds;
    }

    public boolean isRouteJudge() {
        return routeJudge;
    }

    public void setRouteJudge(boolean routeJudge) {
        this.routeJudge = routeJudge;
    }

    public boolean isSessionSummary() {
        return sessionSummary;
    }

    public void setSessionSummary(boolean sessionSummary) {
        this.sessionSummary = sessionSummary;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public int getRateLimitPerMinute() {
        return rateLimitPerMinute;
    }

    public void setRateLimitPerMinute(int rateLimitPerMinute) {
        this.rateLimitPerMinute = rateLimitPerMinute;
    }

    public boolean isRateLimitTrustForwardedFor() {
        return rateLimitTrustForwardedFor;
    }

    public void setRateLimitTrustForwardedFor(boolean rateLimitTrustForwardedFor) {
        this.rateLimitTrustForwardedFor = rateLimitTrustForwardedFor;
    }

    public Model getModel() {
        return model;
    }

    public void setModel(Model model) {
        this.model = model;
    }
}
