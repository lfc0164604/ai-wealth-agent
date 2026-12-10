package com.bank.wealth.mcp.tools;

import com.bank.wealth.mcp.calc.PerformanceCalculator;
import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.core.ToolSupport.Definition;
import com.bank.wealth.mcp.core.ToolSupport.ToolError;
import com.bank.wealth.mcp.data.MockDataRepository;
import com.bank.wealth.mcp.data.Product;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 产品档案、费率、净值表现、条款、底层持仓。 */
public final class ProductTools {
    private static final String AS_OF = "2026-09-30";
    private final MockDataRepository repo;

    public ProductTools(MockDataRepository repo) {
        this.repo = repo;
    }

    public List<Definition> definitions() {
        return List.of(
                new Definition("product_search",
                        "按名称或关键词模糊检索产品，返回候选列表。只知道产品简称时先调用本工具拿到产品代码。",
                        Map.of("query", ToolSupport.prop("string", "产品名称或关键词，如“沪深300ETF联接”"),
                                "product_type", ToolSupport.enumProp(List.of("FUND", "WEALTH", "INSURANCE"),
                                        "可选，限定产品类型")),
                        List.of("query"), this::search),
                new Definition("product_get_profile",
                        "查询单个产品的档案：类型、风险等级、管理人、成立日期、规模、跟踪指数、业绩基准、投资策略、适合客群、费率与条款摘要。",
                        Map.of("product", ToolSupport.prop("string", "产品代码、全称或简称")),
                        List.of("product"), this::profile),
                new Definition("product_get_fees",
                        "查询产品费率：管理费、托管费、申购费、赎回费，单位为百分比。货币基金另返回七日年化。",
                        Map.of("product", ToolSupport.prop("string", "产品代码、全称或简称")),
                        List.of("product"), this::fees),
                new Definition("product_get_performance",
                        "按统一口径计算产品净值表现：成立以来及近1月/3月/6月/1年/3年收益、近1年/3年及成立以来最大回撤、近1年年化波动率。"
                                + "数据不足的指标返回 null 并说明原因，请直接使用计算结果，不要自行估算。",
                        Map.of("product", ToolSupport.prop("string", "产品代码、全称或简称")),
                        List.of("product"), this::performance),
                new Definition("product_get_nav_history",
                        "查询产品历史净值。默认返回最近 45 天内的净值；单个区间最多返回 400 个点，超出时保留区间内最近的 400 个点并置 truncated=true。需要更早的数据请用 start_date、end_date 分段查询。区间收益 =（区间末净值 / 区间首净值 - 1）。",
                        Map.of("product", ToolSupport.prop("string", "产品代码、全称或简称"),
                                "start_date", ToolSupport.prop("string", "可选，起始日期 yyyy-MM-dd"),
                                "end_date", ToolSupport.prop("string", "可选，结束日期 yyyy-MM-dd")),
                        List.of("product"), this::navHistory),
                new Definition("product_get_terms",
                        "查询理财产品的产品说明书要点或保险产品的保险条款要点：投资范围、期限与开放安排、业绩比较基准、保障责任、缴费方式等。",
                        Map.of("product", ToolSupport.prop("string", "产品代码、全称或简称")),
                        List.of("product"), this::terms),
                new Definition("product_get_holdings",
                        "查询基金最近一期报告披露的底层持仓及行业分布，返回报告期、持仓明细与合计占比（占基金净值）。未披露的数据不返回。",
                        Map.of("product", ToolSupport.prop("string", "产品代码、全称或简称")),
                        List.of("product"), this::holdings));
    }

    private Object search(Map<String, Object> args) throws ToolError {
        String type = ToolSupport.str(args, "product_type");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Product p : repo.searchProducts(ToolSupport.required(args, "query"))) {
            if (type != null && !type.isBlank() && !type.equalsIgnoreCase(p.productType)) {
                continue;
            }
            out.add(brief(p));
        }
        return ToolSupport.obj("products", out, "count", out.size(), "data_source", "MOCK_TEST_DATASET");
    }

    private Object profile(Map<String, Object> args) throws ToolError {
        Product p = resolve(args);
        Map<String, Object> m = new LinkedHashMap<>(brief(p));
        m.put("aliases", p.aliases);
        m.put("establish_date", p.establishDate);
        m.put("scale_yi", p.scaleYi);
        m.put("track_index", p.trackIndex);
        m.put("benchmark", p.benchmark);
        m.put("strategy", p.strategy);
        m.put("style", p.style);
        m.put("suitable_for", p.suitableFor);
        m.put("fees_pct", p.fees);
        if (p.fundManager != null) {
            m.put("fund_manager", p.fundManager);
            m.put("fund_manager_since", p.fundManagerSince);
        }
        m.put("terms", p.terms);
        if (p.isMoneyFund()) {
            m.put("yield_7d_annualized_pct", p.cashYield7d);
        }
        m.put("nav_date", "2026-12-04");
        m.put("profile_source", p.profileSource);
        m.put("data_source", p.dataSource);
        return m;
    }

    private Object fees(Map<String, Object> args) throws ToolError {
        Product p = resolve(args);
        Map<String, Object> m = ToolSupport.obj("product_code", p.code, "product_name", p.name,
                "fees_pct", p.fees, "unit", "百分比/年，申购赎回费为单次", "data_source", p.dataSource);
        if (p.isMoneyFund()) {
            m.put("yield_7d_annualized_pct", p.cashYield7d);
            m.put("note", "货币基金净值恒为 1，收益以七日年化展示，不适用净值涨跌口径。");
        }
        return m;
    }

    private Object performance(Map<String, Object> args) throws ToolError {
        Product p = resolve(args);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("product_code", p.code);
        m.put("product_name", p.name);
        if (p.isMoneyFund()) {
            m.put("yield_7d_annualized_pct", p.cashYield7d);
            m.put("note", "货币基金净值恒为 1，不计算净值涨跌幅与最大回撤，请使用七日年化。");
            m.put("formula_version", PerformanceCalculator.FORMULA_VERSION);
            return m;
        }
        PerformanceCalculator.Result r = PerformanceCalculator.compute(p.code, repo.navSeries(p));
        m.put("nav_date", r.navDate());
        m.put("latest_nav", round4(r.latestNav()));
        m.put("first_nav_date", r.firstNavDate().toString());
        m.put("inception_days", LocalDate.parse(r.navDate()).toEpochDay() - r.firstNavDate().toEpochDay());
        m.put("returns_pct", windows(r.returns()));
        m.put("max_drawdown_pct", windows(r.maxDrawdowns()));
        m.put("max_drawdown_note", "回撤以负数表示，最大回撤幅度取其绝对值");
        m.put("volatility_1y_pct", ToolSupport.pct(r.volatility1y()));
        m.put("formula_version", r.formulaVersion());
        m.put("rules", List.of(
                "成立不足一年的区间不计算，状态为 insufficient_history",
                "区间收益 = (区间末净值 / 区间首净值 - 1)，起点取回溯日当日或其之前最近一个净值日"));
        m.put("data_source", p.dataSource);
        return m;
    }

    private static List<Map<String, Object>> windows(List<PerformanceCalculator.Window> ws) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (PerformanceCalculator.Window w : ws) {
            out.add(ToolSupport.obj("window", w.label(), "value_pct", ToolSupport.pct(w.value()),
                    "start_date", w.startDate(), "end_date", w.endDate(), "status", w.status()));
        }
        return out;
    }

    private Object navHistory(Map<String, Object> args) throws ToolError {
        Product p = resolve(args);
        if (p.isMoneyFund()) {
            return ToolSupport.obj("product_code", p.code, "note", "货币基金净值恒为 1，无净值序列。",
                    "yield_7d_annualized_pct", p.cashYield7d);
        }
        List<double[]> all = repo.navSeries(p);
        LocalDate start = parseDate(ToolSupport.str(args, "start_date"), "start_date");
        LocalDate end = parseDate(ToolSupport.str(args, "end_date"), "end_date");
        if (start == null && end == null) {
            start = NavGeneratorLite.endDate(all).minusDays(45);
        }
        List<Map<String, Object>> points = new ArrayList<>();
        int total = 0;
        for (double[] pt : all) {
            LocalDate d = LocalDate.ofEpochDay((long) pt[0]);
            if (start != null && d.isBefore(start)) {
                continue;
            }
            if (end != null && d.isAfter(end)) {
                continue;
            }
            total++;
            points.add(ToolSupport.obj("date", d.toString(), "nav", round4(pt[1])));
        }
        // 超过上限时保留区间内最近的点：调用方几乎总是要“最近一段”的净值，
        // 如果返回最早的点，调用方会把多年前的数据当成最近数据来计算区间指标。
        if (points.size() > 400) {
            points = new ArrayList<>(points.subList(points.size() - 400, points.size()));
        }
        return ToolSupport.obj("product_code", p.code, "product_name", p.name, "count", points.size(),
                "total_in_range", total, "truncated", total > points.size(), "points", points,
                "data_source", p.dataSource);
    }

    private Object terms(Map<String, Object> args) throws ToolError {
        Product p = resolve(args);
        if (p.terms == null || p.terms.isEmpty()) {
            throw new ToolError("terms_not_found", "未收录该产品的说明书或条款要点: " + p.name);
        }
        return ToolSupport.obj("product_code", p.code, "product_name", p.name, "product_type", p.productType,
                "terms", p.terms, "data_source", p.dataSource);
    }

    private Object holdings(Map<String, Object> args) throws ToolError {
        Product p = resolve(args);
        if (!"FUND".equals(p.productType)) {
            throw new ToolError("not_a_fund", "仅基金产品披露底层持仓，当前产品类型为 " + p.productType);
        }
        if (p.holdings.isEmpty()) {
            throw new ToolError("holdings_not_disclosed", "未收录该基金最近一期报告的底层持仓: " + p.name);
        }
        double sum = 0;
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Product.HoldingLine h : p.holdings) {
            sum += h.weight;
            lines.add(ToolSupport.obj("name", h.name, "industry", h.industry, "weight_pct", h.weight, "type", h.type));
        }
        Map<String, Double> byIndustry = new LinkedHashMap<>();
        for (Product.HoldingLine h : p.holdings) {
            if (h.industry != null) {
                byIndustry.merge(h.industry, h.weight, Double::sum);
            }
        }
        return ToolSupport.obj("product_code", p.code, "product_name", p.name, "report_period", "2026Q3",
                "report_date", AS_OF, "disclosed_weight_pct", round2(sum), "holdings", lines,
                "industry_weights_pct", byIndustry,
                "note", "占比为占基金净值比例，来自基金最近一期定期报告，持仓可能已发生变化", "data_source",
                p.dataSource);
    }

    private Product resolve(Map<String, Object> args) throws ToolError {
        String key = ToolSupport.required(args, "product");
        return repo.findProduct(key).orElseThrow(
                () -> new ToolError("product_not_found", "未找到产品: " + key + "，可先用 product_search 检索"));
    }

    static Map<String, Object> brief(Product p) {
        return ToolSupport.obj("product_code", p.code, "product_name", p.name, "product_type", p.productType,
                "asset_class", p.assetClass, "risk_level", p.riskLevel, "manager", p.manager, "tags", p.tags);
    }

    private static LocalDate parseDate(String s, String field) throws ToolError {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(s);
        } catch (RuntimeException e) {
            throw new ToolError("invalid_argument", field + " 格式应为 yyyy-MM-dd: " + s);
        }
    }

    private static final class NavGeneratorLite {
        static LocalDate endDate(List<double[]> s) {
            return LocalDate.ofEpochDay((long) s.get(s.size() - 1)[0]);
        }
    }

    static double round4(double v) {
        return Math.round(v * 10000d) / 10000d;
    }

    static double round2(double v) {
        return Math.round(v * 100d) / 100d;
    }
}
