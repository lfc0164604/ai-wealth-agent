package com.bank.wealth.mcp.tools;

import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.core.ToolSupport.Definition;
import com.bank.wealth.mcp.core.ToolSupport.ToolError;
import com.bank.wealth.mcp.data.Customer.IndexQuote;
import com.bank.wealth.mcp.data.MockDataRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 指数行情与资产走势。 */
public final class MarketTools {
    private final MockDataRepository repo;

    public MarketTools(MockDataRepository repo) {
        this.repo = repo;
    }

    public List<Definition> definitions() {
        return List.of(
                new Definition("market_get_quotes",
                        "查询指数与宏观行情快照（截至 2026-12-04 收盘）。不传 codes 时返回全部。",
                        Map.of("codes", ToolSupport.prop("string", "可选，逗号分隔的指数代码，如 000300.SH,AU9999")),
                        List.of(), this::quotes),
                new Definition("market_get_trend",
                        "查询某类资产的近期走势序列，用于判断趋势而非预测。asset 可选 bond（中债综合指数）、gold（上海金）、equity（沪深300）、dollar（美元指数）。",
                        Map.of("asset", ToolSupport.enumProp(List.of("bond", "gold", "equity", "dollar"), "资产类别"),
                                "days", ToolSupport.prop("integer", "可选，返回最近 N 个交易日，默认 60")),
                        List.of("asset"), this::trend));
    }

    private Object quotes(Map<String, Object> args) throws ToolError {
        String codes = ToolSupport.str(args, "codes");
        List<String> list = new ArrayList<>();
        if (codes != null && !codes.isBlank()) {
            for (String c : codes.split("[,，\\s]+")) {
                if (!c.isBlank()) {
                    list.add(c.trim().toUpperCase());
                }
            }
        }
        List<IndexQuote> qs = repo.quotes(list);
        if (qs.isEmpty() && !list.isEmpty()) {
            throw new ToolError("quote_not_found", "未找到指数: " + list);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (IndexQuote q : qs) {
            out.add(ToolSupport.obj("code", q.code, "name", q.name, "category", q.category, "last", q.last,
                    "change_pct", q.changePct, "as_of", q.asOf, "unit", q.unit));
        }
        return ToolSupport.obj("quotes", out, "data_source", "MOCK_TEST_DATASET");
    }

    private Object trend(Map<String, Object> args) throws ToolError {
        String asset = ToolSupport.required(args, "asset").toLowerCase();
        if (!repo.trendAssets().contains(asset)) {
            throw new ToolError("asset_not_supported", "不支持的资产: " + asset + "，可选 " + repo.trendAssets());
        }
        List<double[]> series = repo.trend(asset, ToolSupport.intArg(args, "days", 60));
        List<Map<String, Object>> points = new ArrayList<>();
        double first = series.isEmpty() ? 0 : series.get(0)[1];
        double last = series.isEmpty() ? 0 : series.get(series.size() - 1)[1];
        for (double[] pt : series) {
            points.add(Map.of("date", java.time.LocalDate.ofEpochDay((long) pt[0]).toString(), "value", pt[1]));
        }
        return ToolSupport.obj("asset", asset, "start_date",
                java.time.LocalDate.ofEpochDay((long) series.get(0)[0]).toString(), "end_date",
                java.time.LocalDate.ofEpochDay((long) series.get(series.size() - 1)[0]).toString(),
                "period_change_pct", first == 0 ? null : Math.round((last / first - 1) * 10000d) / 100d,
                "points", points, "note", "历史走势仅用于描述已发生的趋势，不构成对未来表现的预测",
                "data_source", "MOCK_TEST_DATASET");
    }
}
