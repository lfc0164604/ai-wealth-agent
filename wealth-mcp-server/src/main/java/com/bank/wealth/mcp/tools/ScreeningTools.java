package com.bank.wealth.mcp.tools;

import com.bank.wealth.mcp.calc.PerformanceCalculator;
import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.core.ToolSupport.Definition;
import com.bank.wealth.mcp.data.MockDataRepository;
import com.bank.wealth.mcp.data.Product;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 条件筛选与适当性匹配。 */
public final class ScreeningTools {
    private final MockDataRepository repo;

    public ScreeningTools(MockDataRepository repo) {
        this.repo = repo;
    }

    public List<Definition> definitions() {
        return List.of(
                new Definition("screen_products",
                        "按条件筛选产品，可选条件：产品类型、资产大类、最高风险等级、近一年最低收益、近一年最大回撤上限、"
                                + "成立年限下限、规模下限（亿元）、名称关键词。不传的条件不参与筛选。返回每个入选产品的关键指标。",
                        Map.of("product_type", ToolSupport.enumProp(List.of("FUND", "WEALTH", "INSURANCE"), "产品类型"),
                                "asset_class", ToolSupport.enumProp(List.of("CASH", "FIXED_INCOME", "EQUITY", "GOLD", "INSURANCE"),
                                        "资产大类"),
                                "max_risk_level", ToolSupport.prop("integer", "最高可接受的产品风险等级 1~5"),
                                "min_return_1y_pct", ToolSupport.prop("number", "近一年最低收益（百分数，如 5 表示 5%）"),
                                "max_drawdown_1y_pct", ToolSupport.prop("number", "近一年最大回撤上限（正数幅度，百分数）"),
                                "min_history_years", ToolSupport.prop("number", "成立年限下限（年）"),
                                "min_scale_yi", ToolSupport.prop("number", "最新规模下限（亿元）"),
                                "keyword", ToolSupport.prop("string", "名称或标签关键词，如“红利”“黄金”")),
                        List.of(), this::screen),
                new Definition("suitability_check",
                        "按“产品风险等级不得高于客户风险等级”的规则做适当性匹配。任一方风险等级缺失时返回不匹配并说明原因。",
                        Map.of("customer_id", ToolSupport.prop("string", "客户编号"),
                                "product", ToolSupport.prop("string", "产品代码、全称或简称")),
                        List.of("customer_id", "product"), this::suitability));
    }

    private Object screen(Map<String, Object> args) {
        String type = upper(ToolSupport.str(args, "product_type"));
        String asset = upper(ToolSupport.str(args, "asset_class"));
        Integer maxRisk = ToolSupport.intArg(args, "max_risk_level", null);
        Double minRet = ToolSupport.doubleArg(args, "min_return_1y_pct");
        Double maxDd = ToolSupport.doubleArg(args, "max_drawdown_1y_pct");
        Double minYears = ToolSupport.doubleArg(args, "min_history_years");
        Double minScale = ToolSupport.doubleArg(args, "min_scale_yi");
        String keyword = ToolSupport.str(args, "keyword");
        if (type == null && asset == null && maxRisk == null && minRet == null && maxDd == null && minYears == null
                && minScale == null && (keyword == null || keyword.isBlank())) {
            throw new IllegalArgumentException("screen_products 至少需要一个筛选条件");
        }
        LocalDate asOf = NavGeneratorHolder.MARKET_DATE;
        List<Map<String, Object>> out = new ArrayList<>();
        List<Map<String, Object>> rejected = new ArrayList<>();
        for (Product p : repo.products()) {
            if (type != null && !type.equals(p.productType)) {
                continue;
            }
            if (asset != null && !asset.equals(p.assetClass)) {
                continue;
            }
            if (keyword != null && !keyword.isBlank()
                    && !(MockDataRepository.normalize(p.name + " " + String.join(" ", p.tags) + " " + p.strategy)
                            .contains(MockDataRepository.normalize(keyword)))) {
                continue;
            }
            double years = p.establishDate == null ? 0 : (asOf.toEpochDay() - LocalDate.parse(p.establishDate).toEpochDay()) / 365.0;
            Map<String, Object> row = new LinkedHashMap<>(ProductTools.brief(p));
            row.put("history_years", Math.round(years * 100d) / 100d);
            row.put("scale_yi", p.scaleYi);
            List<String> fail = new ArrayList<>();
            if (maxRisk != null && (p.riskLevel == null || p.riskLevel > maxRisk)) {
                fail.add("risk_level");
            }
            if (minYears != null && years < minYears) {
                fail.add("history");
            }
            if (minScale != null && (p.scaleYi == null || p.scaleYi < minScale)) {
                fail.add("scale");
            }
            Double ret1y = null;
            Double dd1y = null;
            if (minRet != null || maxDd != null) {
                if (p.isMoneyFund()) {
                    ret1y = p.cashYield7d;
                    dd1y = 0.0;
                    row.put("return_1y_pct_basis", "七日年化（货币基金）");
                } else {
                    PerformanceCalculator.Result r = PerformanceCalculator.compute(p.code, repo.navSeries(p));
                    ret1y = pick(r.returns(), "1y");
                    dd1y = pick(r.maxDrawdowns(), "1y");
                }
                if (minRet != null && (ret1y == null || ret1y * 100 < minRet)) {
                    fail.add("return_1y");
                }
                if (maxDd != null && (dd1y == null || Math.abs(dd1y) * 100 > maxDd)) {
                    fail.add("drawdown_1y");
                }
            }
            row.put("return_1y_pct", ToolSupport.pct(ret1y));
            row.put("max_drawdown_1y_pct", ToolSupport.pct(dd1y));
            if (fail.isEmpty()) {
                out.add(row);
            } else if (rejected.size() < 30) {
                rejected.add(ToolSupport.obj("product_name", p.name, "failed_conditions", fail));
            }
        }
        return ToolSupport.obj("conditions", new LinkedHashMap<>(args), "matched_count", out.size(), "products", out,
                "rejected_sample", rejected, "as_of", "2026-12-04", "data_source", "MOCK_TEST_DATASET");
    }

    private Object suitability(Map<String, Object> args) throws ToolSupport.ToolError {
        var customer = repo.findCustomer(ToolSupport.required(args, "customer_id"))
                .orElseThrow(() -> new ToolSupport.ToolError("customer_not_found", "未找到客户"));
        Product p = repo.findProduct(ToolSupport.required(args, "product"))
                .orElseThrow(() -> new ToolSupport.ToolError("product_not_found", "未找到产品"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("customer_id", customer.customerId);
        m.put("customer_risk_level", customer.riskLevel);
        m.put("product_code", p.code);
        m.put("product_name", p.name);
        m.put("product_risk_level", p.riskLevel);
        if (customer.riskLevel == null) {
            m.put("matched", false);
            m.put("reason", "customer_risk_level_missing");
            m.put("advice", "客户风险等级缺失，无法进行适当性匹配，应先完成风险测评");
        } else if (p.riskLevel == null) {
            m.put("matched", false);
            m.put("reason", "product_risk_level_missing");
            m.put("advice", "产品风险等级缺失，需以产品说明书或风险揭示书为准");
        } else {
            boolean ok = p.riskLevel <= customer.riskLevel;
            m.put("matched", ok);
            m.put("reason", ok ? "within_tolerance" : "exceeds_risk_tolerance");
            if (!ok) {
                m.put("advice", "产品风险等级 R" + p.riskLevel + " 高于客户风险等级 R" + customer.riskLevel
                        + "，不匹配，不应主动推荐");
            }
        }
        m.put("rule", "product_risk_level <= customer_risk_level");
        m.put("data_source", "MOCK_TEST_DATASET");
        return m;
    }

    private static Double pick(List<PerformanceCalculator.Window> ws, String label) {
        for (PerformanceCalculator.Window w : ws) {
            if (w.label().equals(label)) {
                return w.value();
            }
        }
        return null;
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.toUpperCase();
    }

    private static final class NavGeneratorHolder {
        static final LocalDate MARKET_DATE = LocalDate.of(2026, 12, 4);
    }
}
