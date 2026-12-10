package com.bank.wealth.mcp.tools;

import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.core.ToolSupport.Definition;
import com.bank.wealth.mcp.core.ToolSupport.ToolError;
import com.bank.wealth.mcp.data.Customer;
import com.bank.wealth.mcp.data.Customer.Holding;
import com.bank.wealth.mcp.data.MockDataRepository;
import com.bank.wealth.mcp.data.Product;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 客户画像、持仓明细与穿透暴露。 */
public final class CustomerTools {
    private static final String AS_OF = "2026-12-04";
    private final MockDataRepository repo;

    public CustomerTools(MockDataRepository repo) {
        this.repo = repo;
    }

    public List<Definition> definitions() {
        return List.of(
                new Definition("customer_get_profile",
                        "查询客户画像：风险等级、风险偏好类型、年龄。风险等级来源一并列出，来源不可靠时请提示客户复核。",
                        Map.of("customer_id", ToolSupport.prop("string", "客户编号，如 test-r2-01")),
                        List.of("customer_id"), this::profile),
                new Definition("customer_get_holdings",
                        "查询客户全部持仓明细，并返回按资产大类的汇总、盈亏和逐条数据质量标记。盈亏与占比已计算好，请直接使用，不要自行加总。",
                        Map.of("customer_id", ToolSupport.prop("string", "客户编号")),
                        List.of("customer_id"), this::holdings),
                new Definition("customer_get_exposure",
                        "穿透计算客户的行业暴露与主题暴露（基于基金最近一期报告披露的底层持仓）。",
                        Map.of("customer_id", ToolSupport.prop("string", "客户编号")),
                        List.of("customer_id"), this::exposure));
    }

    private Object profile(Map<String, Object> args) throws ToolError {
        Customer c = resolve(args);
        Map<String, Object> m = ToolSupport.obj("customer_id", c.customerId, "name", c.name, "risk_level",
                c.riskLevel, "risk_profile", c.riskProfile, "age", c.age, "risk_level_source", c.riskLevelSource,
                "data_source", c.dataSource);
        if (c.riskLevel == null) {
            m.put("warning", "客户风险等级缺失，不能进行适当性匹配，应先引导客户完成风险测评");
        }
        return m;
    }

    private Object holdings(Map<String, Object> args) throws ToolError {
        Customer c = resolve(args);
        List<Holding> rows = repo.holdings(c.customerId).stream().sorted(MockDataRepository.holdingOrder()).toList();
        double mv = 0;
        double cost = 0;
        double pnl = 0;
        int valid = 0;
        int costMissing = 0;
        int ratingMissing = 0;
        Map<String, double[]> byClass = new LinkedHashMap<>();
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Holding h : rows) {
            List<String> dq = new ArrayList<>();
            boolean valueOk = h.marketValueYuan != null && h.marketValueYuan >= 0;
            boolean costOk = h.costAmountYuan != null;
            if (!valueOk) {
                dq.add("market_value_missing");
            }
            if (!costOk) {
                dq.add("cost_missing");
                costMissing++;
            }
            Integer risk = h.riskLevel;
            String riskSource = "holding";
            if (risk == null) {
                ratingMissing++;
                risk = repo.byHoldingName(h.productName).map(p -> p.riskLevel).orElse(null);
                riskSource = risk == null ? "missing" : "product_master";
                dq.add("risk_level_missing_in_holding");
            }
            if (valueOk) {
                valid++;
                mv += h.marketValueYuan;
                double[] acc = byClass.computeIfAbsent(nvl(h.assetClass), k -> new double[3]);
                acc[0] += h.marketValueYuan;
                if (costOk) {
                    acc[1] += h.costAmountYuan;
                    acc[2] += h.marketValueYuan - h.costAmountYuan;
                    cost += h.costAmountYuan;
                    pnl += h.marketValueYuan - h.costAmountYuan;
                }
            }
            Double ret = valueOk && costOk && h.costAmountYuan != 0 ? h.marketValueYuan / h.costAmountYuan - 1 : null;
            lines.add(ToolSupport.obj("product_code", h.productCode, "product_name", h.productName,
                    "asset_class", h.assetClass, "product_type", h.productType,
                    "market_value_yuan", h.marketValueYuan, "cost_amount_yuan", h.costAmountYuan,
                    "pnl_yuan", valueOk && costOk ? round2(h.marketValueYuan - h.costAmountYuan) : null,
                    "return_pct", ToolSupport.pct(ret), "risk_level", risk, "risk_level_source", riskSource,
                    "data_quality_flags", dq));
        }
        List<Map<String, Object>> byClassOut = new ArrayList<>();
        for (Map.Entry<String, double[]> e : byClass.entrySet()) {
            byClassOut.add(ToolSupport.obj("asset_class", e.getKey(), "market_value_yuan", round2(e.getValue()[0]),
                    "share_pct", mv == 0 ? null : round2(e.getValue()[0] / mv * 100),
                    "cost_amount_yuan", round2(e.getValue()[1]), "pnl_yuan", round2(e.getValue()[2])));
        }
        Map<String, Object> dqSummary = new LinkedHashMap<>();
        dqSummary.put("rows", rows.size());
        dqSummary.put("rows_with_valid_market_value", valid);
        dqSummary.put("rows_cost_missing", costMissing);
        dqSummary.put("rows_risk_level_missing", ratingMissing);
        dqSummary.put("note", "盈亏与总成本仅基于成本、市值均有效的记录计算；存在缺失时结果不完整，需在结论中说明");
        return ToolSupport.obj("customer_id", c.customerId, "risk_level", c.riskLevel, "as_of", AS_OF,
                "currency", "CNY",
                "totals", ToolSupport.obj("market_value_yuan", round2(mv), "cost_amount_yuan", round2(cost),
                        "pnl_yuan", round2(pnl), "pnl_pct", cost == 0 ? null : round2(pnl / cost * 100)),
                "by_asset_class", byClassOut, "holdings", lines, "data_quality", dqSummary,
                "data_source", c.dataSource);
    }

    private Object exposure(Map<String, Object> args) throws ToolError {
        Customer c = resolve(args);
        double mv = 0;
        Map<String, Double> industry = new LinkedHashMap<>();
        Map<String, Double> themes = new LinkedHashMap<>();
        double equityMv = 0;
        double goldMv = 0;
        int covered = 0;
        for (Holding h : repo.holdings(c.customerId)) {
            if (h.marketValueYuan == null) {
                continue;
            }
            mv += h.marketValueYuan;
            Product p = repo.byHoldingName(h.productName).orElse(null);
            if (p == null) {
                continue;
            }
            if ("GOLD".equals(h.assetClass)) {
                goldMv += h.marketValueYuan;
                themes.merge("黄金", h.marketValueYuan, Double::sum);
            }
            for (String t : p.tags) {
                themes.merge(t, h.marketValueYuan, Double::sum);
            }
            if ("FUND".equals(p.productType) && !p.holdings.isEmpty()) {
                covered++;
                equityMv += h.marketValueYuan;
                for (Product.HoldingLine hl : p.holdings) {
                    if (hl.industry != null) {
                        industry.merge(hl.industry, h.marketValueYuan * hl.weight / 100, Double::sum);
                    }
                }
            }
        }
        Map<String, Object> industryOut = new LinkedHashMap<>();
        final double total = mv;
        industry.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .forEach(e -> industryOut.put(e.getKey(),
                        ToolSupport.obj("exposure_yuan", round2(e.getValue()), "share_of_portfolio_pct",
                                total == 0 ? null : round2(e.getValue() / total * 100))));
        Map<String, Object> themesOut = new LinkedHashMap<>();
        themes.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .forEach(e -> themesOut.put(e.getKey(),
                        ToolSupport.obj("market_value_yuan", round2(e.getValue()), "share_of_portfolio_pct",
                                total == 0 ? null : round2(e.getValue() / total * 100))));
        return ToolSupport.obj("customer_id", c.customerId, "as_of", AS_OF, "portfolio_market_value_yuan", round2(mv),
                "industry_exposure", industryOut, "theme_exposure", themesOut,
                "funds_with_disclosed_holdings", covered, "disclosed_fund_market_value_yuan", round2(equityMv),
                "note", "行业暴露 = 基金市值 × 底层持仓占比，基于最近一期报告，仅覆盖已披露持仓的基金",
                "data_source", c.dataSource);
    }

    private Customer resolve(Map<String, Object> args) throws ToolError {
        String id = ToolSupport.required(args, "customer_id");
        return repo.findCustomer(id).orElseThrow(() -> new ToolError("customer_not_found", "未找到客户: " + id));
    }

    private static String nvl(String s) {
        return s == null ? "UNKNOWN" : s;
    }

    static double round2(double v) {
        return Math.round(v * 100d) / 100d;
    }
}
