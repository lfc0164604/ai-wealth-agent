package com.bank.wealth.mcp.data;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 客户主数据。测试数据集中风险等级仅能从客户编号约定推导，已显式标注来源。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class Customer {
    public String customerId;
    public String name;
    /** 1~5，缺失为 null。 */
    public Integer riskLevel;
    public String riskProfile;
    public Integer age;
    /** user_id_convention(test_only) / suitability_system */
    public String riskLevelSource;
    public String dataSource = "MOCK_TEST_DATASET";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Holding {
        public String userId;
        public String productCode;
        public String productName;
        public String assetClass;
        public String productType;
        /** 持仓市值（元），缺失为 null。 */
        public Double marketValueYuan;
        /** 持仓成本（元），缺失为 null。 */
        public Double costAmountYuan;
        /** 产品风险等级，缺失为 null。 */
        public Integer riskLevel;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class NewsArticle {
        public String id;
        public String title;
        public String source;
        /** 发布时间，格式 yyyy-MM-dd 或 yyyy-MM-dd HH:mm。 */
        public String publishedAt;
        public String url;
        public String content;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class IndexQuote {
        public String code;
        public String name;
        public String category;
        public double last;
        public double changePct;
        public String asOf;
        public String unit;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ResearchReport {
        public String id;
        public String title;
        public String author;
        public String publishedAt;
        public List<String> tags;
        public String summary;
        /** 章节：标题 -> 正文。 */
        public Map<String, String> sections = new LinkedHashMap<>();
        /** 引用来源：资讯 id 或链接。 */
        public List<String> citations = List.of();
        /** 风险提示。 */
        public List<String> risks = List.of();
    }
}
