package com.bank.wealth.mcp.config;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("wealth.mcp")
public class WealthMcpProperties {
    /** 测试数据目录。 */
    private String dataDir = "./data";
    /** 工具调用留痕库。 */
    private String auditDb = "./data/runtime/mcp-audit.db";
    private String serverName = "wealth-mcp";
    private String serverVersion = "1.0.0";
    private Knowledge knowledge = new Knowledge();

    public Path dataPath() {
        return resolve(dataDir);
    }

    public Path auditDbPath() {
        return resolve(auditDb);
    }

    public Path vectorCachePath() {
        return resolve(knowledge.vectorCache);
    }

    /** 知识库检索参数：关键词 + 向量混合检索。 */
    public static class Knowledge {
        private Embedding embedding = new Embedding();
        /** 关键词得分（按候选池最高分归一）与向量相似度的加权和；只在配置了嵌入模型时生效。 */
        private double bm25Weight = 0.5;
        private double vectorWeight = 0.5;
        /** 向量相似度低于该值的片段不返回（关键词命中的片段同样要过阈值）。两个知识库的相似度分布不同，分别配置。 */
        private double productMinVectorScore = 0.45;
        private double researchMinVectorScore = 0.55;
        /** 关键词（BM25）原始得分低于该值的片段视为关键词没有命中。 */
        private double minBm25Score = 3.0;
        /** 关键词原始得分达到该值的片段视为强命中，不受向量相似度阈值限制。 */
        private double strongBm25Score = 10.0;
        /** 文档向量缓存，重启后不必重新调用嵌入接口。 */
        private String vectorCache = "./data/runtime/kb-vectors.json";

        public Embedding getEmbedding() {
            return embedding;
        }

        public void setEmbedding(Embedding embedding) {
            this.embedding = embedding;
        }

        public double getBm25Weight() {
            return bm25Weight;
        }

        public void setBm25Weight(double bm25Weight) {
            this.bm25Weight = bm25Weight;
        }

        public double getVectorWeight() {
            return vectorWeight;
        }

        public void setVectorWeight(double vectorWeight) {
            this.vectorWeight = vectorWeight;
        }

        public double getProductMinVectorScore() {
            return productMinVectorScore;
        }

        public void setProductMinVectorScore(double productMinVectorScore) {
            this.productMinVectorScore = productMinVectorScore;
        }

        public double getResearchMinVectorScore() {
            return researchMinVectorScore;
        }

        public void setResearchMinVectorScore(double researchMinVectorScore) {
            this.researchMinVectorScore = researchMinVectorScore;
        }

        public double getMinBm25Score() {
            return minBm25Score;
        }

        public void setMinBm25Score(double minBm25Score) {
            this.minBm25Score = minBm25Score;
        }

        public double getStrongBm25Score() {
            return strongBm25Score;
        }

        public void setStrongBm25Score(double strongBm25Score) {
            this.strongBm25Score = strongBm25Score;
        }

        public String getVectorCache() {
            return vectorCache;
        }

        public void setVectorCache(String vectorCache) {
            this.vectorCache = vectorCache;
        }

        /** 嵌入模型（OpenAI 兼容的 /embeddings 接口）。未填写密钥时不启用向量检索。 */
        public static class Embedding {
            private String baseUrl = "https://open.bigmodel.cn/api/paas/v4";
            private String apiKey = "";
            private String model = "embedding-3";
            /** 向量维度，为 0 时使用模型默认维度。 */
            private int dimensions = 1024;
            private long timeoutSeconds = 30;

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

            public String getModel() {
                return model;
            }

            public void setModel(String model) {
                this.model = model;
            }

            public int getDimensions() {
                return dimensions;
            }

            public void setDimensions(int dimensions) {
                this.dimensions = dimensions;
            }

            public long getTimeoutSeconds() {
                return timeoutSeconds;
            }

            public void setTimeoutSeconds(long timeoutSeconds) {
                this.timeoutSeconds = timeoutSeconds;
            }
        }
    }

    /**
     * 解析配置中的路径。相对路径先按启动时的工作目录解析；IDEA、Maven 的工作目录可能是模块目录，
     * 此时若路径的第一级目录只存在于上一级（工程根目录），改按工程根目录解析。
     */
    static Path resolve(String configured) {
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

    public String getDataDir() {
        return dataDir;
    }

    public void setDataDir(String dataDir) {
        this.dataDir = dataDir;
    }

    public String getAuditDb() {
        return auditDb;
    }

    public void setAuditDb(String auditDb) {
        this.auditDb = auditDb;
    }

    public String getServerName() {
        return serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = serverName;
    }

    public String getServerVersion() {
        return serverVersion;
    }

    public void setServerVersion(String serverVersion) {
        this.serverVersion = serverVersion;
    }

    public Knowledge getKnowledge() {
        return knowledge;
    }

    public void setKnowledge(Knowledge knowledge) {
        this.knowledge = knowledge;
    }
}
