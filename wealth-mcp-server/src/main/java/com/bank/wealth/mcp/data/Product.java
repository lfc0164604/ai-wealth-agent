package com.bank.wealth.mcp.data;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 产品主数据（测试数据集，字段结构对齐生产产品主数据中心 Schema）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class Product {
    public String code;
    public String name;
    public List<String> aliases = List.of();
    /** FUND / WEALTH / INSURANCE */
    public String productType;
    /** CASH / FIXED_INCOME / EQUITY / GOLD / INSURANCE */
    public String assetClass;
    public Integer riskLevel;
    public String manager;
    /** 基金经理及其任职起始日（基金产品）。 */
    public String fundManager;
    public String fundManagerSince;
    public String establishDate;
    public Double scaleYi;
    public List<String> tags = List.of();
    public String trackIndex;
    public String benchmark;
    public Map<String, Double> fees = new LinkedHashMap<>();
    /** 货币基金与现金管理类理财的收益展示口径（七日年化），其净值不产生有意义的涨跌幅。 */
    public Double cashYield7d;
    public NavParams nav = new NavParams();
    public String strategy;
    public String style;
    public String suitableFor;
    public Map<String, Object> terms = new LinkedHashMap<>();
    public List<HoldingLine> holdings = List.of();
    /** curated（人工核对）/ auto_derived（按名称规则派生） */
    public String profileSource = "curated";
    public String dataSource = "MOCK_TEST_DATASET";
    public String updatedAt = "2026-12-04";

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class NavParams {
        public double annualDrift = 0.02;
        public double annualVol = 0.03;
        public long seed = 7L;
        /** 最近 5 个交易日的日收益，用于制造题目中“最近净值波动/一直跌”等场景。 */
        public List<Double> lastReturns = List.of();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class HoldingLine {
        public String name;
        public String industry;
        public double weight;
        /** stock / bond / cash / gold / other */
        public String type = "stock";
    }

    /** 现金类产品：货币基金与现金管理类理财，收益以七日年化展示，不适用净值涨跌口径。 */
    public boolean isMoneyFund() {
        return cashYield7d != null;
    }
}
