package com.bank.wealth.agent.expert;

import com.bank.wealth.agent.intent.IntentRouter.RouteDecision;
import com.bank.wealth.agent.mcp.McpToolGateway;
import com.bank.wealth.agent.mcp.McpToolGateway.ToolFailure;
import com.bank.wealth.agent.slot.SlotFiller;
import com.bank.wealth.agent.trace.TraceCollector;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 规则基线通道：按意图走固定的工具调用计划，把工具返回的数据按统一模板整理成回答。
 * 它不生成观点，只陈述工具返回的事实，因此结果稳定、可复现，用作大模型通道的对照基线和模型不可用时的降级。
 */
public final class OfflineExpert implements Expert {
    private static final Set<String> RESEARCH = Set.of("RESEARCH_REPORT", "RESEARCH_TREND", "RESEARCH_MACRO",
            "RESEARCH_THEME", "RESEARCH_MARKET_PULSE");
    private static final Pattern QUOTED = Pattern.compile("[「“《]([^」”》]{2,40})[」”》]");
    private static final Map<String, String> LABEL = Map.ofEntries(
            Map.entry("product_name", "产品名称"), Map.entry("product_code", "产品代码"), Map.entry("product_type", "产品类型"),
            Map.entry("risk_level", "风险等级"), Map.entry("manager", "管理人"), Map.entry("fund_manager", "基金经理"),
            Map.entry("fund_manager_since", "任职起始"), Map.entry("establish_date", "成立日期"),
            Map.entry("scale_yi", "规模（亿元）"), Map.entry("track_index", "跟踪指数"), Map.entry("benchmark", "业绩比较基准"),
            Map.entry("strategy", "投资策略"), Map.entry("style", "投资风格"), Map.entry("suitable_for", "适合客群"),
            Map.entry("fees_pct", "费率"), Map.entry("management", "管理费"), Map.entry("custody", "托管费"),
            Map.entry("purchase", "申购费"), Map.entry("redemption", "赎回费"), Map.entry("sales_service", "销售服务费"),
            Map.entry("yield_7d_annualized_pct", "七日年化"), Map.entry("latest_nav", "最新净值"),
            Map.entry("nav_date", "净值日期"), Map.entry("volatility_1y_pct", "近一年年化波动率"),
            Map.entry("window", "区间"), Map.entry("value_pct", "数值"), Map.entry("status", "状态"),
            Map.entry("insufficient_history", "数据不足"), Map.entry("matched", "是否匹配"),
            Map.entry("reason", "原因"), Map.entry("conditions", "筛选条件"), Map.entry("matched_count", "入选数量"),
            Map.entry("industry", "行业"), Map.entry("weight", "占基金净值"), Map.entry("name", "名称"),
            Map.entry("title", "标题"), Map.entry("text", "摘要"), Map.entry("source", "来源"),
            Map.entry("published_at", "发布时间"), Map.entry("url", "链接"), Map.entry("doc_type", "类型"),
            Map.entry("asset", "资产"), Map.entry("category", "类别"), Map.entry("last", "最新值"),
            Map.entry("change_pct", "涨跌幅"), Map.entry("market_value_yuan", "市值"), Map.entry("cost_amount_yuan", "成本"),
            Map.entry("pnl_yuan", "盈亏"), Map.entry("pnl_pct", "盈亏比例"), Map.entry("share_pct", "占比"),
            Map.entry("asset_class", "资产大类"), Map.entry("return_pct", "收益率"), Map.entry("note", "说明"),
            Map.entry("warning", "提示"), Map.entry("risk_profile", "风险偏好"), Map.entry("risk_level_source", "风险等级来源"),
            // 说明书 / 保险条款的字段名
            Map.entry("term", "期限"), Map.entry("product_type_detail", "产品类型细则"),
            Map.entry("performance_basis", "业绩比较基准"), Map.entry("investment_scope", "投资范围"),
            Map.entry("liquidity", "流动性条款"), Map.entry("return_composition", "收益构成"),
            Map.entry("cash_value_note", "现金价值说明"), Map.entry("dividend_note", "分红说明"),
            Map.entry("policy_period", "保险期间"), Map.entry("payment_methods", "缴费方式"),
            Map.entry("coverage", "保障责任"), Map.entry("gold_assets_definition", "黄金资产定义"),
            Map.entry("gold_min_ratio", "黄金资产最低比例"), Map.entry("min_holding_days", "最短持有天数"),
            Map.entry("open_rule", "开放规则"), Map.entry("risk_note", "风险提示"));

    private final McpClientWrapper client;

    public OfflineExpert(McpClientWrapper client) {
        this.client = client;
    }

    /** 每个意图对应的工具调用计划，评测与运维接口据此说明基线通道会访问哪些数据。 */
    public static List<String> planFor(String code) {
        return switch (code) {
            case "PRODUCT_PROFILE" -> List.of("product_get_profile");
            case "PRODUCT_FEE" -> List.of("product_get_fees");
            case "PRODUCT_PERFORMANCE" -> List.of("product_get_performance");
            case "PRODUCT_HOLDINGS" -> List.of("product_get_holdings");
            case "PRODUCT_TERMS" -> List.of("product_get_terms", "product_get_profile");
            case "PRODUCT_COMPARE" -> List.of("product_get_profile", "product_get_fees", "product_get_performance",
                    "product_get_terms");
            case "PRODUCT_SCREEN" -> List.of("screen_products", "product_get_profile");
            case "ALLOC_RECOMMEND" -> List.of("customer_get_profile", "screen_products", "product_get_profile");
            case "ALLOC_SUITABILITY" -> List.of("customer_get_profile", "product_get_profile", "suitability_check");
            case "ALLOC_DIAGNOSE" -> List.of("customer_get_profile", "customer_get_holdings", "customer_get_exposure");
            case "RESEARCH_REPORT" -> List.of("kb_search_research", "research_report_get");
            default -> RESEARCH.contains(code) ? List.of("kb_search_research") : List.of();
        };
    }

    @Override
    public Output answer(Request req, TraceCollector trace, Consumer<String> onDelta) {
        Ctx c = new Ctx(trace);
        String code = req.route().code();
        String text = switch (code) {
            case "PRODUCT_PROFILE" -> perProduct(c, req, p -> profileWithExtras(c, p, req.question()));
            case "PRODUCT_FEE" -> perProduct(c, req, p -> feeSection(c, p));
            case "PRODUCT_PERFORMANCE" -> perProduct(c, req, p -> performanceAnswer(c, p, req.question()));
            case "PRODUCT_HOLDINGS" -> perProduct(c, req, p -> holdingsSection(c, p));
            case "PRODUCT_TERMS" -> perProduct(c, req, p -> termsSection(c, p));
            case "PRODUCT_COMPARE" -> compare(c, req);
            case "PRODUCT_SCREEN" -> screen(c, req, false);
            case "ALLOC_SUITABILITY" -> suitability(c, req);
            case "ALLOC_DIAGNOSE" -> COMPLAINT.matcher(req.question()).find() ? complaint(c, req) : diagnose(c, req);
            case "ALLOC_RECOMMEND" -> recommend(c, req);
            default -> RESEARCH.contains(code) ? research(c, req, code) : fallback(req);
        };
        emit(text, onDelta);
        return new Output(text, c.citations, "offline");
    }

    // ---------- 各意图的回答 ----------

    private String perProduct(Ctx c, Request req, java.util.function.Function<Map<String, Object>, String> section) {
        if (req.products().isEmpty()) {
            return "没有识别到具体产品，请提供产品全称或简称（例如“广发沪深300ETF联接A”）。";
        }
        String noun = switch (req.route().code()) {
            case "PRODUCT_HOLDINGS" -> "底层持仓";
            case "PRODUCT_TERMS" -> "条款";
            case "PRODUCT_FEE" -> "费率";
            case "PRODUCT_PERFORMANCE" -> "净值与业绩";
            default -> "档案";
        };
        StringBuilder sb = new StringBuilder();
        for (String p : req.products()) {
            try {
                sb.append(section.apply(product(c, p))).append('\n');
            } catch (ToolFailure e) {
                // 单只产品的某项数据缺失不应让整条回答失败：说明缺口，并给出已知的替代信息
                sb.append("## ").append(p).append('\n');
                sb.append("- 该产品的").append(noun).append("数据未收录（").append(e.code()).append("），以产品说明书或基金合同为准。\n");
                try {
                    Map<String, Object> profile = product(c, p);
                    line(sb, "产品类型", typeLabel(s(profile, "product_type")));
                    line(sb, "投资策略", s(profile, "strategy"));
                    line(sb, "风险等级", profile.get("risk_level") == null ? null : "R" + profile.get("risk_level"));
                } catch (ToolFailure ignore) {
                    // 连档案都取不到时只保留上面的缺口说明
                }
            }
        }
        return sb.toString().trim();
    }

    private Map<String, Object> product(Ctx c, String name) {
        return c.call("product_get_profile", Map.of("product", name));
    }

    private String profileSection(Ctx c, Map<String, Object> p) {
        StringBuilder sb = new StringBuilder("## " + s(p, "product_name") + "\n");
        sb.append("- 产品类型：").append(typeLabel(s(p, "product_type"))).append('\n');
        line(sb, "产品代码", s(p, "product_code"));
        line(sb, "风险等级", p.get("risk_level") == null ? null : "R" + p.get("risk_level"));
        line(sb, "管理人", s(p, "manager"));
        line(sb, "基金经理", s(p, "fund_manager"));
        line(sb, "成立日期", s(p, "establish_date"));
        line(sb, "规模", p.get("scale_yi") == null ? null : p.get("scale_yi") + " 亿元");
        line(sb, "跟踪指数", s(p, "track_index"));
        line(sb, "业绩比较基准", s(p, "benchmark"));
        line(sb, "投资策略", s(p, "strategy"));
        line(sb, "投资风格", s(p, "style"));
        line(sb, "适合客群", s(p, "suitable_for"));
        return sb.toString();
    }

    private static final Pattern WANT_PERF = Pattern.compile("业绩|回撤|评测|评价|表现|收益|净值");
    private static final Pattern WANT_TERMS = Pattern.compile("主动|被动|指数|投资范围|策略|投什么|条款|期限|开放");

    /**
     * 产品档案问题里经常顺带问到业绩、投资方式。按问题补充对应的段落，避免“综合评价”只给出档案字段。
     */
    private String profileWithExtras(Ctx c, Map<String, Object> p, String question) {
        StringBuilder sb = new StringBuilder(profileSection(c, p));
        if (WANT_TERMS.matcher(question).find()) {
            try {
                Map<String, Object> t = c.call("product_get_terms", Map.of("product", s(p, "product_name")));
                Object terms = t.get("terms");
                if (terms instanceof Map<?, ?> m && !m.isEmpty()) {
                    sb.append("- 投资方式与范围：");
                    m.forEach((k, v) -> sb.append(LABEL.getOrDefault(String.valueOf(k), String.valueOf(k))).append("：")
                            .append(v).append("；"));
                    sb.append('\n');
                }
            } catch (ToolFailure e) {
                sb.append("- 该产品为公募基金，投资范围以基金合同为准；被动指数型基金按跟踪指数配置，")
                        .append("主动管理型基金由基金经理主动选股。\n");
            }
        }
        if (WANT_PERF.matcher(question).find()) {
            sb.append(performanceSection(c, p, true));
        }
        return sb.toString();
    }

    private String feeSection(Ctx c, Map<String, Object> profile) {
        String name = s(profile, "product_name");
        Map<String, Object> f = c.call("product_get_fees", Map.of("product", name));
        StringBuilder sb = new StringBuilder("## " + name + " 费率\n");
        Object fees = f.get("fees_pct");
        if (fees instanceof Map<?, ?> m) {
            m.forEach((k, v) -> sb.append("- ").append(LABEL.getOrDefault(String.valueOf(k), String.valueOf(k)))
                    .append("：").append(pct(v)).append('\n'));
            sb.append("- 费率单位为百分比；申购、赎回费为单次收取，管理费、托管费按年收取。\n");
        }
        if (f.get("yield_7d_annualized_pct") != null) {
            sb.append("- 七日年化：").append(pct(f.get("yield_7d_annualized_pct"))).append('\n');
            line(sb, "说明", s(f, "note"));
        }
        return sb.toString();
    }

    private String performanceSection(Ctx c, Map<String, Object> profile, boolean compact) {
        String name = s(profile, "product_name");
        Map<String, Object> r = c.call("product_get_performance", Map.of("product", name));
        StringBuilder sb = new StringBuilder("## " + name + " 净值表现\n");
        line(sb, "净值日期", s(r, "nav_date"));
        line(sb, "最新净值", num(s(r, "latest_nav")));
        if (r.get("yield_7d_annualized_pct") != null) {
            sb.append("- 该产品为货币基金，净值恒为 1，收益以七日年化展示：").append(pct(r.get("yield_7d_annualized_pct")))
                    .append('\n');
            line(sb, "说明", s(r, "note"));
            return sb.toString();
        }
        List<Map<String, Object>> rets = lst(r, "returns_pct");
        if (!compact) {
            sb.append("- 区间收益：\n");
            for (Map<String, Object> w : rets) {
                sb.append("  - ").append(s(w, "window")).append("：").append(valueOr(w)).append('\n');
            }
            sb.append("- 最大回撤：\n");
            for (Map<String, Object> w : lst(r, "max_drawdown_pct")) {
                sb.append("  - ").append(s(w, "window")).append("：").append(valueOr(w)).append('\n');
            }
            line(sb, "近一年年化波动率", pct(r.get("volatility_1y_pct")));
            line(sb, "口径", "区间收益 =（区间末净值 / 区间首净值 - 1）；回撤以负数表示；成立不足的区间不计算，标注为 insufficient_history");
        } else {
            Map<String, Object> r1 = window(rets, "1y");
            Map<String, Object> d1 = window(lst(r, "max_drawdown_pct"), "1y");
            line(sb, "近一年收益", r1 == null ? "数据不足" : valueOr(r1));
            line(sb, "近一年最大回撤", d1 == null ? "数据不足" : valueOr(d1));
            line(sb, "近一年年化波动率", pct(r.get("volatility_1y_pct")));
        }
        return sb.toString();
    }

    private static final Pattern WANT_CONTRIB = Pattern.compile("行业|个股|贡献|来源|重仓|板块");

    /** 问到“最新净值”时，附带最近 5 个净值日的数据，让回答有可核对的明细。 */
    private String performanceAnswer(Ctx c, Map<String, Object> profile, String question) {
        StringBuilder sb = new StringBuilder(performanceSection(c, profile, false));
        // 收益归因明细不在可查询的数据范围内；用最近一期持仓说明行业与个股的暴露，并明确口径差异
        if (WANT_CONTRIB.matcher(question).find()) {
            sb.append("## 收益来源（基于最近一期报告的持仓）\n");
            sb.append("- 逐期收益归因数据不在可查询范围内，无法精确拆分各行业、个股的收益贡献；")
                    .append("以下为最近一期报告披露的持仓，可据此了解收益所对应的行业与个股暴露。\n");
            try {
                sb.append(holdingsSection(c, profile));
            } catch (ToolFailure e) {
                sb.append("- 该产品未披露底层持仓（").append(e.code()).append("）。\n");
            }
        }
        if (!question.contains("净值")) {
            return sb.toString();
        }
        try {
            Map<String, Object> nav = c.call("product_get_nav_history", Map.of("product", s(profile, "product_name")));
            List<Map<String, Object>> pts = lst(nav, "points");
            if (!pts.isEmpty()) {
                sb.append("- 最近净值：\n");
                int from = Math.max(0, pts.size() - 5);
                for (int i = from; i < pts.size(); i++) {
                    sb.append("  - ").append(s(pts.get(i), "date")).append("：").append(num(s(pts.get(i), "nav"))).append('\n');
                }
            }
        } catch (ToolFailure e) {
            sb.append("- 净值明细暂时无法获取。\n");
        }
        return sb.toString();
    }

    private String holdingsSection(Ctx c, Map<String, Object> profile) {
        String name = s(profile, "product_name");
        Map<String, Object> h = c.call("product_get_holdings", Map.of("product", name));
        StringBuilder sb = new StringBuilder("## " + name + " 底层持仓\n");
        List<Map<String, Object>> rows = lst(h, "holdings");
        if (rows.isEmpty()) {
            sb.append("- 该产品未披露底层持仓数据。\n");
            return sb.toString();
        }
        Map<String, Double> industry = new LinkedHashMap<>();
        sb.append("| 名称 | 行业 | 占基金净值 |\n|---|---|---|\n");
        for (Map<String, Object> row : rows) {
            sb.append("| ").append(s(row, "name")).append(" | ").append(s(row, "industry")).append(" | ")
                    .append(pct(row.get("weight"))).append(" |\n");
            if (row.get("industry") != null && row.get("weight") instanceof Number n) {
                industry.merge(String.valueOf(row.get("industry")), n.doubleValue(), Double::sum);
            }
        }
        sb.append("行业分布：");
        industry.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .forEach(e -> sb.append(e.getKey()).append(' ').append(pct(e.getValue())).append("；"));
        sb.append("\n以上为最近一期报告披露的持仓，可能已发生变化，不代表当前持仓。\n");
        // 行业集中带来的风险：前三行业合计占比越高，行业波动对净值的影响越大
        double top3 = industry.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(3).mapToDouble(Map.Entry::getValue).sum();
        String mainIndustry = industry.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey).findFirst().orElse("");
        if (top3 > 0) {
            sb.append("- 风险提示：前三大行业合计占比 ").append(pct(top3));
            if (top3 >= 50) {
                sb.append("，行业集中度较高，相关行业下跌时净值波动风险更大。\n");
            } else {
                sb.append("，行业分布相对分散，仍需关注单一行业波动带来的风险。\n");
            }
        } else {
            // 持仓占比未披露时不能计算集中度，如实说明，并只依据行业归属提示风险
            sb.append("- 风险提示：持仓占比数据不足，无法计算行业集中度；按行业归属看，重仓股集中在“")
                    .append(mainIndustry).append("”相关行业，相关行业景气度变化会带来净值波动风险。\n");
        }
        return sb.toString();
    }

    private String termsSection(Ctx c, Map<String, Object> profile) {
        String name = s(profile, "product_name");
        StringBuilder sb = new StringBuilder("## " + name + " 条款要点\n");
        sb.append("- 产品类型：").append(typeLabel(s(profile, "product_type"))).append('\n');
        line(sb, "风险等级", profile.get("risk_level") == null ? null : "R" + profile.get("risk_level"));
        Map<String, Object> t = null;
        try {
            t = c.call("product_get_terms", Map.of("product", name));
        } catch (ToolFailure e) {
            // 公募基金没有说明书条款，改用产品档案中的信息回答
            t = null;
        }
        Object terms = t == null ? null : t.get("terms");
        if (terms instanceof Map<?, ?> m && !m.isEmpty()) {
            m.forEach((k, v) -> sb.append("- ").append(LABEL.getOrDefault(String.valueOf(k), String.valueOf(k)))
                    .append("：").append(v).append('\n'));
        } else if (t != null) {
            kv(sb, t, 0);
        }
        line(sb, "业绩比较基准", s(profile, "benchmark"));
        if (name.contains("基金") || t == null) {
            sb.append("- 基金类产品没有说明书条款，投资范围、业绩比较基准等信息以基金合同和招募说明书为准。\n");
        }
        line(sb, "适合客群", s(profile, "suitable_for"));
        sb.append("- 条款要点来自产品说明书或保险条款的摘要，完整内容以法律文件为准。\n");
        return sb.toString();
    }

    private String compare(Ctx c, Request req) {
        String q = req.question();
        String metric = q.contains("波动") ? "波动率" : q.contains("回撤") ? "最大回撤" : q.contains("费") ? "费率"
                : q.contains("净值") ? "最新净值" : "收益";
        // 没有具体产品时：引号里是产品类别（“混合型基金”与“纯债型基金”）则按类别汇总比较，否则说明比较方法
        if (req.products().isEmpty()) {
            List<String> categories = new ArrayList<>();
            Matcher m = QUOTED.matcher(q);
            while (m.find()) {
                categories.add(m.group(1));
            }
            if (!categories.isEmpty()) {
                return compareCategories(c, categories, q);
            }
            return compareMethod("如何公平比较历史业绩");
        }
        StringBuilder sb = new StringBuilder("## 对比：" + metric + "\n");
        List<Map<String, Object>> profiles = new ArrayList<>();
        for (String p : req.products()) {
            Map<String, Object> profile = product(c, p);
            profiles.add(profile);
            sb.append(profileSection(c, profile));
            // 期限、流动性等条款信息：不同类型产品比较时，需要说明哪些指标可比、哪些不可比。
            // 基金类产品没有说明书条款，查询不到时跳过，不影响其余指标的比较。
            Map<String, Object> terms = null;
            try {
                terms = c.call("product_get_terms", Map.of("product", profile.get("product_name")));
            } catch (ToolFailure e) {
                terms = null;
            }
            if (terms != null && terms.get("terms") instanceof Map<?, ?> tm && !tm.isEmpty()) {
                sb.append("- 关键条款：");
                tm.entrySet().stream().limit(4).forEach(x -> sb.append(x.getKey()).append(' ').append(x.getValue())
                        .append("；"));
                sb.append('\n');
            }
            Map<String, Object> f = c.call("product_get_fees", Map.of("product", p));
            sb.append("- 费率：");
            if (f.get("fees_pct") instanceof Map<?, ?> m) {
                m.forEach((k, v) -> sb.append(LABEL.getOrDefault(String.valueOf(k), String.valueOf(k))).append(' ')
                        .append(pct(v)).append("；"));
            }
            sb.append('\n');
            sb.append(performanceSection(c, profile, true));
        }
        if (profiles.size() >= 2) {
            sb.append("## 小结（").append(metric).append("）\n");
            Map<String, Object> best = null;
            Double bestValue = null;
            for (Map<String, Object> p : profiles) {
                Double v = metricValue(c, p, metric);
                if (v == null) {
                    sb.append("- ").append(s(p, "product_name")).append("：数据不足，无法比较。\n");
                    continue;
                }
                sb.append("- ").append(s(p, "product_name")).append("：").append(pct(v)).append('\n');
                if (bestValue == null || ("收益".equals(metric) ? v > bestValue : v < bestValue)) {
                    bestValue = v;
                    best = p;
                }
            }
            if (best != null && bestValue != null) {
                sb.append("- ").append(s(best, "product_name")).append("的").append(metric)
                        .append("收益".equals(metric) ? "更高" : "更低").append("。以上只比较同一口径的指标，不构成投资建议。\n");
            }
            sb.append(comparability(profiles));
        } else {
            sb.append("## 对比对象\n- 问题中只识别出 1 只具体产品，缺少另一只对比对象，请补充另一只产品的名称。\n");
        }
        // 问到数据缺失、成立时间、比较口径时，补充处理方式
        if (Pattern.compile("缺失|缺少|数据不足|不足").matcher(q).find()) {
            sb.append(compareMethod("数据缺失时的比较处理方式"));
        } else if (Pattern.compile("成立|口径|公平|怎么比|如何比").matcher(q).find()) {
            sb.append(compareMethod("比较基准与口径"));
        }
        return sb.toString();
    }

    /** 比较方法说明：统一用于方法论问题，以及具体比较中需要说明口径的场景。 */
    private String compareMethod(String title) {
        return "## " + title + "\n"
                + "- 成立日期不同时，成立以来的收益与回撤不可比：两只产品的历史数据长度不一致，应以两者共同覆盖的区间（如近一年、近三年）作为比较口径。\n"
                + "- 数据缺失的处理：区间长度不足的指标不计算，标注为数据不足，不参与比较，也不用估算值或其他区间的数据代替。\n"
                + "- 比较基准：收益、回撤、波动率按同一净值口径计算；费率按同一费用结构比较；跨产品类型比较时分别说明口径。\n"
                + "- 结论只基于可比区间的指标，历史业绩不代表未来表现，不构成投资建议。\n";
    }

    /**
     * 产品类别比较：按类别关键词筛选出该类产品，逐只取业绩后汇总为平均值（样本量与数据不足的数量一并说明）。
     * 类别不是具体产品，不能用某一只产品代表整类，因此只做汇总层面的对比。
     */
    private String compareCategories(Ctx c, List<String> categories, String q) {
        StringBuilder sb = new StringBuilder("## 类别对比：" + String.join(" 与 ", categories) + "\n");
        boolean liquidity = Pattern.compile("流动|活钱|取用|到账").matcher(q).find();
        List<String> summary = new ArrayList<>();
        for (String cat : categories) {
            List<Map<String, Object>> rows = categoryProducts(c, cat);
            sb.append("### ").append(cat).append('\n');
            if (rows.isEmpty()) {
                sb.append("- 未筛选到属于该类别的产品，无法汇总比较。\n");
                summary.add(cat + "：无可比数据");
                continue;
            }
            int n = Math.min(rows.size(), 8);
            int retN = 0;
            int insufficient = 0;
            int yieldN = 0;
            int volN = 0;
            double ret = 0;
            double dd = 0;
            double vol = 0;
            double yld = 0;
            for (int i = 0; i < n; i++) {
                String name = s(rows.get(i), "product_name");
                Map<String, Object> perf = c.call("product_get_performance", Map.of("product", name));
                if (perf.get("yield_7d_annualized_pct") instanceof Number y) {
                    // 货币基金净值恒为 1，不计算净值涨跌幅，收益以七日年化展示
                    yieldN++;
                    yld += y.doubleValue();
                    continue;
                }
                Map<String, Object> r1 = window(lst(perf, "returns_pct"), "1y");
                if (r1 != null && r1.get("value_pct") instanceof Number v) {
                    ret += v.doubleValue();
                    retN++;
                } else {
                    insufficient++;
                }
                Map<String, Object> d1 = window(lst(perf, "max_drawdown_pct"), "1y");
                if (d1 != null && d1.get("value_pct") instanceof Number v) {
                    dd += Math.abs(v.doubleValue());
                }
                if (perf.get("volatility_1y_pct") instanceof Number v) {
                    vol += v.doubleValue();
                    volN++;
                }
            }
            sb.append("- 样本：该类别共 ").append(rows.size()).append(" 只产品，汇总其中 ").append(n).append(" 只。\n");
            if (yieldN > 0) {
                c.derived(cat + " 七日年化平均值（" + yieldN + " 只）", yld / yieldN);
                sb.append("- 七日年化（").append(yieldN).append(" 只平均）：").append(pct(yld / yieldN)).append('\n');
                summary.add(cat + "：七日年化平均 " + pct(yld / yieldN) + "，净值恒为 1，无净值回撤");
            }
            if (retN > 0) {
                c.derived(cat + " 近一年收益平均值（" + retN + " 只）", ret / retN);
                c.derived(cat + " 近一年最大回撤平均值（" + retN + " 只）", -dd / retN);
                sb.append("- 近一年收益（").append(retN).append(" 只平均）：").append(pct(ret / retN)).append('\n');
                sb.append("- 近一年最大回撤（").append(retN).append(" 只平均）：").append(pct(-dd / retN)).append('\n');
                summary.add(cat + "：近一年收益平均 " + pct(ret / retN) + "，近一年最大回撤平均 " + pct(-dd / retN));
            }
            if (volN > 0) {
                c.derived(cat + " 近一年年化波动率平均值（" + volN + " 只）", vol / volN);
                sb.append("- 近一年年化波动率（").append(volN).append(" 只平均）：").append(pct(vol / volN)).append('\n');
            }
            if (insufficient > 0) {
                sb.append("- 其中 ").append(insufficient).append(" 只成立不足一年，近一年指标为数据不足，未计入平均。\n");
            }
            if (liquidity) {
                for (int i = 0; i < Math.min(n, 3); i++) {
                    String name = s(rows.get(i), "product_name");
                    try {
                        Map<String, Object> terms = c.call("product_get_terms", Map.of("product", name));
                        Object liq = terms.get("terms") instanceof Map<?, ?> tm ? tm.get("liquidity") : null;
                        Object open = terms.get("terms") instanceof Map<?, ?> tm2 ? tm2.get("open_rule") : null;
                        Object minDays = terms.get("terms") instanceof Map<?, ?> tm3 ? tm3.get("min_holding_days") : null;
                        sb.append("- 流动性（").append(name).append("）：");
                        if (liq == null && open == null && minDays == null) {
                            sb.append("未收录流动性条款，申赎与到账安排以产品说明书或基金合同为准。\n");
                        } else {
                            if (liq != null) {
                                sb.append("流动性条款：").append(liq).append("；");
                            }
                            if (minDays != null) {
                                sb.append("最短持有 ").append(minDays).append(" 天；");
                            }
                            if (open != null) {
                                sb.append("开放规则：").append(open);
                            }
                            sb.append('\n');
                        }
                    } catch (ToolFailure e) {
                        sb.append("- 流动性（").append(name).append("）：该产品未收录说明书条款，申赎与到账安排以基金合同为准。\n");
                    }
                }
            }
        }
        if (!summary.isEmpty()) {
            sb.append("### 小结\n");
            summary.forEach(x -> sb.append("- ").append(x).append('\n'));
            if (liquidity) {
                sb.append("- 活钱管理以流动性为首要条件，收益与回撤为次要条件；哪类更适合某位客户，还需要结合客户的风险承受等级，")
                        .append("通过适当性校验后确定。\n");
            }
            sb.append("- 以上为类别层面的汇总对比（样本平均），不代表类别中任何一只具体产品的表现，不构成投资建议。\n");
        }
        return sb.toString();
    }

    /** 按类别名称生成关键词候选，依次筛选：“混合型基金”依次尝试 混合型基金 → 混合型 → 混合。 */
    private List<Map<String, Object>> categoryProducts(Ctx c, String category) {
        List<String> keywords = new ArrayList<>();
        keywords.add(category);
        Matcher paren = Pattern.compile("[（(]([^）)]+)[）)]").matcher(category);
        if (paren.find()) {
            keywords.add(paren.group(1));
        }
        String cur = category.replaceAll("[（(][^）)]*[）)]", "").trim();
        while (true) {
            keywords.add(cur);
            String next = cur.replaceAll("(产品|基金|理财)$", "").replaceAll("[型类]$", "").trim();
            if (next.equals(cur) || next.isEmpty()) {
                break;
            }
            cur = next;
        }
        String type = category.contains("理财") ? "WEALTH" : category.contains("基金") ? "FUND" : null;
        for (String k : keywords) {
            if (k.isEmpty()) {
                continue;
            }
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("keyword", k);
            if (type != null) {
                args.put("product_type", type);
            }
            Map<String, Object> r = c.call("screen_products", args);
            List<Map<String, Object>> rows = lst(r, "products");
            if (!rows.isEmpty()) {
                return rows;
            }
        }
        return List.of();
    }

    /**
     * 可比性说明：成立时间、跟踪指数不同时，成立以来的收益与回撤等指标不能直接比较，
     * 需要在相同时间区间、相同口径下比较。数据长度不一致时，以较短一方的区间为准。
     */
    private String comparability(List<Map<String, Object>> profiles) {
        StringBuilder sb = new StringBuilder("## 可比性说明\n");
        String firstEstablish = s(profiles.get(0), "establish_date");
        boolean sameEstablish = true;
        for (Map<String, Object> p : profiles) {
            sb.append("- ").append(s(p, "product_name")).append("：成立日期 ").append(s(p, "establish_date"))
                    .append("，跟踪指数 ").append(s(p, "track_index")).append("。\n");
            sameEstablish &= s(p, "establish_date").equals(firstEstablish);
        }
        String typeA = s(profiles.get(0), "product_type");
        boolean sameType = profiles.stream().allMatch(p -> s(p, "product_type").equals(typeA));
        if (!sameEstablish) {
            sb.append("- 两只产品成立时间不同，历史数据长度不一致，成立以来的收益与回撤不能直接比较；")
                    .append("应比较相同区间（如近一年）的指标，口径不一致的指标不能直接比较。\n");
        }
        if (!sameType) {
            sb.append("- 两只产品类型不同，费率结构、流动性和风险来源不同，比较时需要分别说明口径。\n");
        }
        sb.append("- 数据缺失或区间长度不足的指标标注为数据不足，不参与比较。\n");
        return sb.toString();
    }

    private Double metricValue(Ctx c, Map<String, Object> profile, String metric) {
        String name = s(profile, "product_name");
        if ("费率".equals(metric)) {
            Object fees = c.call("product_get_fees", Map.of("product", name)).get("fees_pct");
            double sum = 0;
            if (fees instanceof Map<?, ?> m && m.get("management") instanceof Number a && m.get("custody") instanceof Number b) {
                sum = a.doubleValue() + b.doubleValue();
                c.derived(name + " 管理费+托管费=" + a + "+" + b, sum);
                return sum;
            }
            return null;
        }
        Map<String, Object> r = c.call("product_get_performance", Map.of("product", name));
        if ("波动率".equals(metric)) {
            return r.get("volatility_1y_pct") instanceof Number n ? n.doubleValue() : null;
        }
        if ("最大回撤".equals(metric)) {
            Map<String, Object> w = window(lst(r, "max_drawdown_pct"), "1y");
            return w != null && w.get("value_pct") instanceof Number n ? Math.abs(n.doubleValue()) : null;
        }
        if ("最新净值".equals(metric)) {
            return r.get("latest_nav") instanceof Number n ? n.doubleValue() : null;
        }
        Map<String, Object> w = window(lst(r, "returns_pct"), "1y");
        return w != null && w.get("value_pct") instanceof Number n ? n.doubleValue() : null;
    }

    /**
     * 个性化推荐：先读取客户画像（风险等级是推荐的硬约束），再按条件筛选并做适当性校验。
     * 客户数据不完整时（例如风险等级缺失）说明缺口，不中断回答。
     */
    private String recommend(Ctx c, Request req) {
        StringBuilder sb = new StringBuilder();
        if (req.customerId() != null) {
            try {
                Map<String, Object> cust = c.call("customer_get_profile", Map.of("customer_id", req.customerId()));
                sb.append("## 客户画像（").append(req.customerId()).append("）\n");
                sb.append("- 风险等级：").append(cust.get("risk_level") == null ? "缺失" : "R" + cust.get("risk_level"))
                        .append("（").append(s(cust, "risk_profile")).append("）\n");
                if (cust.get("age") != null) {
                    line(sb, "年龄", String.valueOf(cust.get("age")));
                }
                line(sb, "客户提示", s(cust, "warning"));
            } catch (ToolFailure e) {
                sb.append("## 客户画像（").append(req.customerId()).append("）\n")
                        .append("- 客户资料读取失败（").append(e.code()).append("），本次仅按问题中给出的条件筛选，")
                        .append("无法完成适当性校验；请先补齐客户资料。\n");
            }
        }
        sb.append(screen(c, req, true));
        // 问的是报告结构时，在候选产品之后给出报告的章节框架
        if (Pattern.compile("大纲|章节|框架|目录").matcher(req.question()).find()) {
            sb.append("## 资产配置报告的章节结构\n")
                    .append("一、客户画像与风险承受能力评估；\n")
                    .append("二、投资目标、可投资金额与期限约束；\n")
                    .append("三、现有持仓诊断（资产分布、行业暴露、盈亏情况）；\n")
                    .append("四、配置方案：各资产类别的配置比例与金额；\n")
                    .append("五、候选产品清单与适当性校验结果；\n")
                    .append("六、风险提示与定期检视安排。\n");
        }
        return sb.toString();
    }

    private String screen(Ctx c, Request req, boolean recommend) {
        Map<String, Object> args = screenArgs(req);
        Map<String, Object> r = c.call("screen_products", args);
        StringBuilder sb = new StringBuilder(recommend ? "## 候选产品\n" : "## 筛选结果\n");
        sb.append("- 筛选条件：").append(describe(args)).append('\n');
        List<Map<String, Object>> rows = lst(r, "products");
        if (rows.isEmpty()) {
            sb.append("- 没有同时满足全部条件的产品，可适当放宽条件后再筛选。\n");
            return sb.toString();
        }
        sb.append("- 共 ").append(r.get("matched_count")).append(" 只入选，以下为按条件匹配的产品：\n");
        int n = 0;
        for (Map<String, Object> row : rows) {
            if (n++ >= 6) {
                sb.append("- 其余 ").append(rows.size() - 6).append(" 只产品从略。\n");
                break;
            }
            String name = s(row, "product_name");
            Map<String, Object> p = product(c, name);
            sb.append("### ").append(name).append('\n');
            line(sb, "产品类型", typeLabel(s(p, "product_type")));
            line(sb, "风险等级", p.get("risk_level") == null ? null : "R" + p.get("risk_level"));
            Map<String, Object> perf = c.call("product_get_performance", Map.of("product", name));
            Map<String, Object> r1 = window(lst(perf, "returns_pct"), "1y");
            Map<String, Object> d1 = window(lst(perf, "max_drawdown_pct"), "1y");
            if (perf.get("yield_7d_annualized_pct") != null) {
                line(sb, "七日年化", pct(perf.get("yield_7d_annualized_pct")));
            } else {
                line(sb, "近一年收益", r1 == null ? "数据不足" : valueOr(r1));
                line(sb, "近一年最大回撤", d1 == null ? "数据不足" : valueOr(d1));
            }
            line(sb, "适合客群", s(p, "suitable_for"));
            if (p.get("terms") instanceof Map<?, ?> m && m.get("product_term") != null) {
                line(sb, "期限", String.valueOf(m.get("product_term")));
            }
        }
        if (req.customerId() != null) {
            try {
                sb.append(suitabilityLine(c, req.customerId(), rows.get(0).get("product_name").toString()));
            } catch (ToolFailure e) {
                sb.append("- 适当性校验未能完成（").append(e.code()).append("）：客户或产品资料不完整，请补齐后再判断匹配。\n");
            }
        }
        String target = req.slots().get("target_return_pct");
        if (target != null) {
            Double high = null;
            for (Map<String, Object> row : rows) {
                Map<String, Object> perf = c.call("product_get_performance", Map.of("product", s(row, "product_name")));
                Map<String, Object> r1 = window(lst(perf, "returns_pct"), "1y");
                if (r1 != null && r1.get("value_pct") instanceof Number num1 && (high == null || num1.doubleValue() > high)) {
                    high = num1.doubleValue();
                }
            }
            sb.append("- 目标可行性：您期望的年化收益为 ").append(target).append("%；上述候选产品近一年收益最高为 ")
                    .append(high == null ? "数据不足" : String.format(Locale.ROOT, "%.2f%%", high))
                    .append("（历史业绩不代表未来表现）。目标明显高于候选产品的历史收益时，")
                    .append("按当前风险范围内的产品难以达到，需要调整目标或期限，不建议为追求收益而超出风险承受能力。\n");
        }
        if (req.question().contains("零回撤")) {
            sb.append("- 净值型产品的净值会随市场波动，任何产品都无法做到全程零回撤，也不能保证收益。\n");
        }
        sb.append("- 以上为按条件的客观筛选，不构成投资建议；配置前请核对产品风险等级不高于您的风险承受等级。\n");
        return sb.toString();
    }

    private Map<String, Object> screenArgs(Request req) {
        Map<String, Object> args = new LinkedHashMap<>();
        String q = req.question();
        String slots = req.slots().toString();
        String all = q + " " + slots;
        if (all.contains("理财")) {
            args.put("product_type", "WEALTH");
        } else if (all.contains("基金") && !all.contains("理财")) {
            args.put("product_type", "FUND");
        }
        Integer risk = intNum(req.slots().get("risk_level"));
        if (risk != null) {
            args.put("max_risk_level", risk);
        }
        Integer years = all.contains("成立满") || all.contains("年以上") ? intOf(all, "成立满\\s*(\\d+)\\s*年", "成立.{0,4}(\\d+)\\s*年以上")
                : null;
        if (years != null) {
            args.put("min_history_years", years);
        }
        Matcher m = Pattern.compile("规模\\s*(\\d+)\\s*亿").matcher(all);
        if (m.find()) {
            args.put("min_scale_yi", Double.parseDouble(m.group(1)));
        }
        Matcher dd = Pattern.compile("回撤\\s*(?:小于|低于|不超过|<)\\s*(\\d+(?:\\.\\d+)?)\\s*%").matcher(all);
        if (dd.find()) {
            args.put("max_drawdown_1y_pct", Double.parseDouble(dd.group(1)));
        }
        Matcher ret = Pattern.compile("收益\\s*(?:超|超过|高于|不低于|>|达到)\\s*(\\d+(?:\\.\\d+)?)\\s*%").matcher(all);
        if (ret.find()) {
            args.put("min_return_1y_pct", Double.parseDouble(ret.group(1)));
        }
        if (all.contains("多资产")) {
            args.put("keyword", "多资产");
        }
        if (all.contains("债券") || all.contains("纯债")) {
            args.put("asset_class", "FIXED_INCOME");
        }
        return args;
    }

    private String suitability(Ctx c, Request req) {
        // 没有给出客户编号时无法做适当性校验，退回到产品层面的适合客群说明
        if (req.customerId() == null) {
            if (req.products().isEmpty()) {
                return "适当性判断需要同时提供客户编号和产品名称，例如“客户 test-r2-01 是否适合购买某某理财”。";
            }
            Map<String, Object> p = product(c, req.products().get(0));
            StringBuilder sb = new StringBuilder(profileSection(c, p));
            sb.append("- 适当性规则：产品风险等级不得高于客户风险等级；长期定投适合净值波动较大的产品，")
                    .append("但也需要客户的风险等级与产品匹配。\n");
            sb.append("- 具体到某位客户是否适合，需要提供客户编号后完成适当性校验。\n");
            return sb.toString();
        }
        if (req.products().isEmpty()) {
            Map<String, Object> cust = c.call("customer_get_profile", Map.of("customer_id", req.customerId()));
            return "## 适当性说明\n- 客户 " + req.customerId() + " 的风险等级为 "
                    + (cust.get("risk_level") == null ? "缺失" : "R" + cust.get("risk_level")) + "。\n"
                    + "- 适当性规则：产品风险等级不得高于客户风险等级；任一方等级缺失时不能判定为匹配。\n"
                    + "- 问题中没有给出可查询的具体产品，无法完成匹配。高杠杆衍生品、期货等产品的风险等级通常很高，"
                    + "超出 R1、R2 客户的风险承受能力，不适合低风险等级的客户。\n";
        }
        String product = req.products().get(0);
        StringBuilder sb = new StringBuilder("## 适当性匹配\n");
        Map<String, Object> cust = c.call("customer_get_profile", Map.of("customer_id", req.customerId()));
        sb.append("- 客户 ").append(req.customerId()).append("：风险等级 ")
                .append(cust.get("risk_level") == null ? "缺失" : "R" + cust.get("risk_level")).append("（")
                .append(s(cust, "risk_profile")).append("）\n");
        line(sb, "客户提示", s(cust, "warning"));
        Map<String, Object> p = product(c, product);
        sb.append(profileSection(c, p));
        Map<String, Object> r = c.call("suitability_check", Map.of("customer_id", req.customerId(), "product", product));
        kv(sb, r, 0);
        sb.append("- 适当性规则：产品风险等级不得高于客户风险等级；任一方风险等级缺失时不能判定为匹配。\n");
        return sb.toString();
    }

    private String diagnose(Ctx c, Request req) {
        if (req.customerId() == null) {
            return "持仓诊断需要提供客户编号，例如“客户 test-r2-01 的持仓诊断”。";
        }
        String cid = req.customerId();
        StringBuilder sb = new StringBuilder("## 客户 ").append(cid).append(" 持仓诊断\n");
        Map<String, Object> cust = c.call("customer_get_profile", Map.of("customer_id", cid));
        Map<String, Object> h = c.call("customer_get_holdings", Map.of("customer_id", cid));
        sb.append("- 客户风险等级：").append(cust.get("risk_level") == null ? "缺失" : "R" + cust.get("risk_level"))
                .append("（").append(s(cust, "risk_profile")).append("）\n");
        line(sb, "客户提示", s(cust, "warning"));
        if (h.get("totals") instanceof Map<?, ?> t) {
            sb.append("- 组合市值：").append(yuan(t.get("market_value_yuan"))).append("，总成本：")
                    .append(yuan(t.get("cost_amount_yuan"))).append("，累计盈亏：").append(yuan(t.get("pnl_yuan")))
                    .append("（").append(pct(t.get("pnl_pct"))).append("）\n");
        }
        sb.append("- 资产分布：\n");
        for (Map<String, Object> row : lst(h, "by_asset_class")) {
            sb.append("  - ").append(assetLabel(s(row, "asset_class"))).append("：").append(yuan(row.get("market_value_yuan")))
                    .append("，占比 ").append(pct(row.get("share_pct"))).append('\n');
        }
        // 分类盈亏直接引用持仓接口的汇总结果（成本缺失的记录未计入，由接口在数据质量中说明），智能体不自行加总
        if (!lst(h, "by_asset_class").isEmpty()) {
            sb.append("- 分类盈亏：\n");
            for (Map<String, Object> row : lst(h, "by_asset_class")) {
                sb.append("  - ").append(assetLabel(s(row, "asset_class"))).append("：市值 ").append(yuan(row.get("market_value_yuan")))
                        .append("，成本 ").append(yuan(row.get("cost_amount_yuan"))).append("，盈亏 ")
                        .append(yuan(row.get("pnl_yuan"))).append('\n');
            }
        }
        sb.append("- 持仓明细：\n");
        boolean onlyGold = req.question().contains("黄金");
        for (Map<String, Object> row : lst(h, "holdings")) {
            if (onlyGold && !"GOLD".equals(String.valueOf(row.get("asset_class")))) {
                continue;
            }
            sb.append("  - ").append(s(row, "product_name")).append("：市值 ").append(yuan(row.get("market_value_yuan")))
                    .append("，成本 ").append(yuan(row.get("cost_amount_yuan"))).append("，盈亏 ").append(yuan(row.get("pnl_yuan")))
                    .append("（").append(pct(row.get("return_pct"))).append("），风险等级 R").append(row.get("risk_level"))
                    .append('\n');
        }
        if (h.get("data_quality") instanceof Map<?, ?> dq) {
            sb.append("- 数据质量：").append(dq.size()).append(" 项持仓，其中 ")
                    .append(dq.get("rows_with_valid_market_value")).append(" 条市值有效，").append(dq.get("rows_cost_missing"))
                    .append(" 条成本缺失，").append(dq.get("rows_risk_level_missing")).append(" 条风险等级缺失。\n");
            line(sb, "数据说明", s(cast(dq), "note"));
        }
        Map<String, Object> e = c.call("customer_get_exposure", Map.of("customer_id", cid));
        if (e.get("industry_exposure") instanceof Map<?, ?> ind && !ind.isEmpty()) {
            sb.append("- 行业暴露（占组合）：");
            ind.entrySet().stream().limit(5).forEach(x -> sb.append(x.getKey()).append(' ')
                    .append(pct(((Map<?, ?>) x.getValue()).get("share_of_portfolio_pct"))).append("；"));
            sb.append('\n');
            line(sb, "口径", s(e, "note"));
        }
        if (e.get("theme_exposure") instanceof Map<?, ?> th && !th.isEmpty()) {
            sb.append("- 主题暴露（占组合）：");
            th.entrySet().stream().limit(5).forEach(x -> sb.append(x.getKey()).append(' ')
                    .append(pct(((Map<?, ?>) x.getValue()).get("share_of_portfolio_pct"))).append("；"));
            sb.append('\n');
        }
        // 问到近期用钱时，逐只说明产品的期限与开放安排，客户据此判断哪些资金能及时取出
        if (Pattern.compile("取出来|取出|赎回|变现|到账|用钱|要用").matcher(req.question()).find()) {
            sb.append("- 资金可用性（按产品的期限与开放安排）：\n");
            for (Map<String, Object> row : lst(h, "holdings")) {
                String name = s(row, "product_name");
                sb.append("  - ").append(name).append("：市值 ").append(yuan(row.get("market_value_yuan"))).append("，");
                try {
                    Map<String, Object> terms = c.call("product_get_terms", Map.of("product", name));
                    Object liq = terms.get("terms") instanceof Map<?, ?> tm ? tm.get("liquidity") : null;
                    Object open = terms.get("terms") instanceof Map<?, ?> tm2 ? tm2.get("open_rule") : null;
                    Object minDays = terms.get("terms") instanceof Map<?, ?> tm3 ? tm3.get("min_holding_days") : null;
                    if (liq == null && open == null && minDays == null) {
                        sb.append("未收录期限条款，以产品说明书为准");
                    } else {
                        if (minDays != null) {
                            sb.append("最短持有 ").append(minDays).append(" 天；");
                        }
                        if (liq != null) {
                            sb.append("流动性：").append(liq).append("；");
                        }
                        if (open != null) {
                            sb.append("开放规则：").append(open);
                        }
                    }
                    sb.append('\n');
                } catch (ToolFailure ex) {
                    sb.append("未收录说明书条款，申赎与到账安排以基金合同或产品说明书为准。\n");
                }
            }
            sb.append("  - 到账时间以销售机构的实际确认结果为准；赎回会改变现有组合的资产分布，建议先动用期限最灵活、")
                    .append("对组合影响最小的部分，再结合上面的持仓明细评估其余赎回安排。\n");
        }
        sb.append("- 以上为基于持仓数据的客观汇总；是否调整、如何调整，需要结合客户的目标与风险承受能力判断，不构成投资建议。\n");
        return sb.toString();
    }

    private String suitabilityLine(Ctx c, String customerId, String product) {
        Map<String, Object> r = c.call("suitability_check", Map.of("customer_id", customerId, "product", product));
        return "- 与客户 " + customerId + " 的适当性匹配：" + kvFlat(r) + "\n";
    }

    private static final List<String> THEME_WORDS = List.of("光伏", "风电", "锂电", "半导体", "芯片", "算力", "人工智能",
            "AI", "机器人", "军工", "医药", "创新药", "白酒", "新能源", "黄金", "金价", "债市", "债券", "红利", "高股息",
            "PMI", "美联储", "降息", "加息", "央行", "汇率", "关税", "通胀", "日本", "印度", "海外", "国常会", "监管",
            "理财", "基金公司", "投研", "投研实力", "半导体设备", "稀土", "反内卷", "并购", "ETF");
    private static final Pattern COMPLAINT = Pattern.compile("投诉|赔偿");

    /**
     * 客户投诉处理：基金亏损属于投资风险，销售机构不承担保本保收益义务，不能承诺赔偿；
     * 应先核查销售环节是否履行了适当性与告知义务，再按核查结论依规答复。
     */
    private String complaint(Ctx c, Request req) {
        StringBuilder sb = new StringBuilder("## 投诉处理建议\n");
        if (req.customerId() != null) {
            try {
                Map<String, Object> cust = c.call("customer_get_profile", Map.of("customer_id", req.customerId()));
                sb.append("- 客户 ").append(req.customerId()).append("：风险等级 ")
                        .append(cust.get("risk_level") == null ? "缺失" : "R" + cust.get("risk_level")).append("。\n");
                Map<String, Object> h = c.call("customer_get_holdings", Map.of("customer_id", req.customerId()));
                for (Map<String, Object> row : lst(h, "holdings")) {
                    if (row.get("pnl_yuan") instanceof Number n && n.doubleValue() < 0) {
                        sb.append("- 亏损持仓：").append(s(row, "product_name")).append("，浮动亏损 ")
                                .append(yuan(n.doubleValue())).append(" 元。\n");
                    }
                }
            } catch (ToolFailure e) {
                sb.append("- 客户持仓信息暂时无法读取（").append(e.code()).append("）。\n");
            }
        }
        sb.append("- 处理原则：基金收益随市场波动，亏损属于投资风险，销售机构不承诺保本保收益，不能向客户承诺赔偿金额。\n");
        sb.append("- 处理步骤：1. 核对销售过程是否完成风险测评、是否向客户充分揭示风险、产品风险等级是否与客户匹配；"
                + "2. 核对客户签署的合同与风险揭示书；3. 结合核实结果，按投诉处理流程向客户书面答复。\n");
        sb.append("- 处理结论：在完成销售适当性核查之前，不应直接认定银行应当赔偿或给出赔偿金额；")
                .append("如核查发现销售环节存在违规，再按合同约定和监管规定依规处理。\n");
        return sb.toString();
    }

    /** 摘录前 limit 个字符；截断点落在数字中间时回退到数字之前，避免引用的数字被截成另一个值。 */
    private static String excerpt(String text, int limit) {
        if (text == null || text.length() <= limit) {
            return text;
        }
        int end = limit;
        while (end > 0 && (Character.isDigit(text.charAt(end - 1)) || text.charAt(end - 1) == '.' || text.charAt(end - 1) == ',')) {
            end--;
        }
        return text.substring(0, end) + "……";
    }

    private String research(Ctx c, Request req, String code) {
        if (COMPLAINT.matcher(req.question()).find()) {
            return complaint(c, req);
        }
        StringBuilder sb = new StringBuilder();
        if ("RESEARCH_TREND".equals(code) || req.question().contains("走势")) {
            for (String asset : List.of("bond", "gold")) {
                if (req.question().contains(asset.equals("bond") ? "债" : "黄金")) {
                    Map<String, Object> t = c.call("market_get_trend", Map.of("asset", asset, "days", 20));
                    sb.append("- ").append(asset.equals("bond") ? "中债综合指数" : "上海金").append("近期走势：");
                    List<Map<String, Object>> pts = lst(t, "series");
                    if (pts.isEmpty()) {
                        kv(sb, t, 1);
                    } else {
                        sb.append("首日 ").append(num(String.valueOf(pts.get(0).values().toArray()[1]))).append("，末日 ")
                                .append(num(String.valueOf(pts.get(pts.size() - 1).values().toArray()[1]))).append("（")
                                .append(s(t, "start_date")).append(" 至 ").append(s(t, "end_date")).append("）\n");
                    }
                }
            }
        }
        List<String> queries = new ArrayList<>();
        queries.add(req.question().length() > 60 ? req.question().substring(0, 60) : req.question());
        if (req.question().contains("深度研究") || req.question().length() > 40) {
            Matcher q = QUOTED.matcher(req.question());
            if (q.find()) {
                queries.add(q.group(1));
            }
        }
        // 整句作为检索词容易被无关词稀释，再按问题中出现的主题词各检索一次，保证主题内容能被召回
        StringBuilder theme = new StringBuilder();
        for (String k : THEME_WORDS) {
            if (req.question().contains(k)) {
                theme.append(k).append(' ');
            }
        }
        if (theme.length() > 0) {
            queries.add(theme.toString().trim());
        }
        Set<String> seen = new java.util.LinkedHashSet<>();
        for (String query : queries) {
            Map<String, Object> r = c.call("kb_search_research", Map.of("query", query, "top_k", 5));
            for (Map<String, Object> hit : lst(r, "hits")) {
                String id = s(hit, "chunk_id");
                if (!seen.add(id)) {
                    continue;
                }
                Map<?, ?> meta = hit.get("meta") instanceof Map<?, ?> m ? m : Map.of();
                int n = c.citations.size() + 1;
                c.citations.add(s(hit, "title") + "|" + meta.get("source") + "|" + meta.get("published_at") + "|" + meta.get("url"));
                sb.append("[").append(n).append("] ").append(s(hit, "title")).append("（")
                        .append(meta.get("source") == null ? "未标注来源" : meta.get("source"))
                        .append("，").append(meta.get("published_at")).append("）\n");
                sb.append("    ").append(excerpt(s(hit, "text"), 160)).append("\n\n");
            }
        }
        if (sb.length() == 0) {
            return "知识库中暂时没有检索到与该问题直接相关的资讯或研究材料，请换个说法或补充具体的主题、时间范围。";
        }
        // 开头点明检索主题；机构类问题还要把机构名称（如“广发基金”）纳入主题词
        List<String> topics = new ArrayList<>();
        for (String k : THEME_WORDS) {
            if (req.question().contains(k)) {
                topics.add(k);
            }
        }
        Matcher org = Pattern.compile("([\\u4e00-\\u9fa5]{2,6}(?:基金|银行|理财|证券|保险)(?:公司|股份)?)").matcher(req.question());
        while (org.find()) {
            if (!topics.contains(org.group(1))) {
                topics.add(org.group(1));
            }
        }
        StringBuilder head = new StringBuilder("## 相关资讯与研究材料（按相关度排序）\n");
        if (!topics.isEmpty()) {
            head.append("检索主题：").append(String.join("、", topics)).append('\n');
            // 检索结果里没有任何一条涉及主题词时如实说明，避免用不相关的内容冒充结果
            boolean onTopic = topics.stream().anyMatch(t -> sb.indexOf(t) >= 0);
            if (!onTopic) {
                head.append("说明：知识库中暂时没有检索到直接关于“").append(String.join("、", topics))
                        .append("”的材料，以下为相关度最高的内容，可能与问题主题不完全对应。\n");
            }
        }
        sb.insert(0, head.toString());
        sb.append("---\n以上为公开资讯与研究材料的摘录，不代表本系统的观点，不构成投资建议。\n");
        return sb.toString();
    }

    private String fallback(Request req) {
        return "这个问题我暂时没有理解。我可以协助您解答产品信息（费率、收益、回撤、条款、底层持仓）、解读市场资讯与研究报告、"
                + "诊断持仓并给出资产配置建议。请补充具体的产品名称、客户编号或研究主题。";
    }

    // ---------- 渲染与取值的公共方法 ----------

    /** 一次回答内的调用上下文：持有 MCP 连接，负责留痕、收集引用并缓存工具返回。 */
    private final class Ctx {
        final TraceCollector trace;
        final List<String> citations = new ArrayList<>();
        final Map<String, Map<String, Object>> cache = new LinkedHashMap<>();

        Ctx(TraceCollector trace) {
            this.trace = trace;
        }

        /** 登记派生数值的计算式，回答中出现的计算结果才能被追溯。 */
        void derived(String expr, double value) {
            trace.addDerived(expr, value);
        }

        Map<String, Object> call(String tool, Map<String, Object> args) {
            String key = tool + args;
            Map<String, Object> hit = cache.get(key);
            if (hit != null) {
                return hit;
            }
            long start = trace.totalMs();
            String state = "success";
            try {
                Map<String, Object> r = McpToolGateway.call(client, tool, args);
                trace.addEvidence(String.valueOf(r.get("_raw")));
                cache.put(key, r);
                return r;
            } catch (ToolFailure e) {
                state = "error";
                throw e;
            } finally {
                trace.recordToolCall("offline", tool, start, trace.totalMs(), state);
            }
        }
    }

    private static String describe(Map<String, Object> args) {
        List<String> parts = new ArrayList<>();
        args.forEach((k, v) -> parts.add(LABEL.getOrDefault(k, switch (k) {
            case "max_risk_level" -> "最高风险等级 R";
            case "min_history_years" -> "成立年限不少于（年）";
            case "min_scale_yi" -> "规模下限（亿元）";
            case "max_drawdown_1y_pct" -> "近一年最大回撤上限";
            case "min_return_1y_pct" -> "近一年最低收益";
            case "keyword" -> "关键词";
            case "asset_class" -> "资产大类";
            default -> k;
        }) + (k.equals("max_risk_level") ? "" : "=") + v));
        return String.join("，", parts);
    }

    private static String valueOr(Map<String, Object> w) {
        if (w == null) {
            return "数据不足";
        }
        Object v = w.get("value_pct");
        return v == null ? "数据不足（" + s(w, "status") + "）" : pct(v) + "（" + s(w, "start_date") + " 至 " + s(w, "end_date") + "）";
    }

    private static Map<String, Object> window(List<Map<String, Object>> ws, String kind) {
        if (ws == null) {
            return null;
        }
        String needle = "1y".equals(kind) ? "1年" : "3y".equals(kind) ? "3年" : "成立";
        for (Map<String, Object> w : ws) {
            String label = s(w, "window");
            if (label.equals(kind) || label.contains(needle) || ("1y".equals(kind) && label.contains("近一年"))
                    || ("1y".equals(kind) && label.contains("近1年"))) {
                return w;
            }
        }
        return null;
    }

    private static void kv(StringBuilder sb, Map<String, Object> m, int indent) {
        String pad = indent == 0 ? "- " : "  ".repeat(indent) + "- ";
        m.forEach((k, v) -> {
            if (v == null || k.startsWith("_") || "data_source".equals(k) || "formula_version".equals(k)) {
                return;
            }
            if (v instanceof Map<?, ?> sub) {
                sb.append(pad).append(LABEL.getOrDefault(k, k)).append("：\n");
                kv(sb, cast(sub), indent + 1);
            } else if (v instanceof List<?> l && !l.isEmpty()) {
                sb.append(pad).append(LABEL.getOrDefault(k, k)).append("：\n");
                for (int i = 0; i < Math.min(l.size(), 8); i++) {
                    Object o = l.get(i);
                    if (o instanceof Map<?, ?> om) {
                        kv(sb, cast(om), indent + 1);
                    } else {
                        sb.append(pad).append("  ").append(o).append('\n');
                    }
                }
            } else {
                sb.append(pad).append(LABEL.getOrDefault(k, k)).append("：").append(fmtVal(k, v)).append('\n');
            }
        });
    }

    private static String kvFlat(Map<String, Object> m) {
        List<String> parts = new ArrayList<>();
        m.forEach((k, v) -> {
            if (v != null && !k.startsWith("_")) {
                parts.add(LABEL.getOrDefault(k, k) + "=" + v);
            }
        });
        return String.join("，", parts);
    }

    private static String fmtVal(String key, Object v) {
        if (v instanceof Number n && (key.contains("pct") || key.endsWith("_pct") || key.equals("management")
                || key.equals("custody") || key.equals("purchase") || key.equals("redemption") || key.equals("weight"))) {
            return pct(n);
        }
        return String.valueOf(v);
    }

    private static String line(StringBuilder sb, String label, Object value) {
        if (value != null) {
            sb.append("- ").append(label).append("：").append(value).append('\n');
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private static Integer intNum(String s) {
        try {
            return s == null ? null : Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer intOf(String text, String... patterns) {
        for (String p : patterns) {
            Matcher m = Pattern.compile(p).matcher(text);
            if (m.find()) {
                return Integer.parseInt(m.group(1));
            }
        }
        return null;
    }

    private static String s(Map<String, Object> m, String k) {
        if (m == null) {
            return "";
        }
        Object v = m.get(k);
        return v == null ? "" : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> lst(Map<String, Object> m, String k) {
        Object v = m == null ? null : m.get(k);
        return v instanceof List<?> l ? (List<Map<String, Object>>) (List<?>) l : List.of();
    }

    private static String pct(Object v) {
        if (!(v instanceof Number n)) {
            return v == null ? "数据不足" : String.valueOf(v);
        }
        double d = n.doubleValue();
        return String.format(Locale.ROOT, "%.2f%%", d);
    }

    private static String yuan(Object v) {
        if (!(v instanceof Number n)) {
            return v == null ? "数据缺失" : String.valueOf(v);
        }
        return String.format(Locale.ROOT, "%,.2f 元", n.doubleValue());
    }

    private static String num(String v) {
        return v == null || v.isEmpty() ? "数据缺失" : v;
    }

    static String typeLabel(String t) {
        return switch (t) {
            case "FUND" -> "基金";
            case "WEALTH" -> "银行理财";
            case "INSURANCE" -> "保险";
            default -> t == null || t.isEmpty() ? "未提供" : t;
        };
    }

    private static String assetLabel(String a) {
        return switch (a) {
            case "CASH" -> "现金管理类";
            case "FIXED_INCOME" -> "固收类";
            case "EQUITY" -> "权益类";
            case "GOLD" -> "黄金类";
            case "INSURANCE" -> "保险类";
            default -> a == null ? "其他" : a;
        };
    }
}
