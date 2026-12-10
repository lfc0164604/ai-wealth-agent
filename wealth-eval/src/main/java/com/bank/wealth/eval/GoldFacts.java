package com.bank.wealth.eval;

import com.bank.wealth.agent.mcp.McpToolGateway;
import com.fasterxml.jackson.core.type.TypeReference;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 黄金事实：评测用的预期数值不取自被测系统的计算结果，而是由评测程序独立得出。
 * 费率、基准、等级等直接读产品主数据；盈亏直接读持仓明细；
 * 收益与回撤用评测程序自己的公式，基于净值序列重新计算，与被测系统的计算结果形成“双算比对”。
 */
public final class GoldFacts {
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    record Product(String code, String name, List<String> aliases, Map<String, Object> raw) {}

    private final List<Product> products = new ArrayList<>();
    private final Map<String, List<Map<String, Object>>> holdings = new LinkedHashMap<>();
    private final Map<String, Object> customers = new LinkedHashMap<>();
    private final McpClientWrapper mcp;
    private final Map<String, List<double[]>> navCache = new LinkedHashMap<>();
    private final List<String> notes = new ArrayList<>();

    public GoldFacts(Path dataDir, McpClientWrapper mcp) throws Exception {
        this.mcp = mcp;
        load(dataDir.resolve("products.json"));
        load(dataDir.resolve("products_auto.json"));
        for (Map<String, Object> h : MAPPER.readValue(dataDir.resolve("holdings.json").toFile(),
                new TypeReference<List<Map<String, Object>>>() {})) {
            holdings.computeIfAbsent(String.valueOf(h.get("userId")), k -> new ArrayList<>()).add(h);
        }
        for (Map<String, Object> c : MAPPER.readValue(dataDir.resolve("customers.json").toFile(),
                new TypeReference<List<Map<String, Object>>>() {})) {
            customers.put(String.valueOf(c.get("customerId")), c);
        }
    }

    private void load(Path file) throws Exception {
        if (!Files.exists(file)) {
            return;
        }
        for (Map<String, Object> p : MAPPER.readValue(file.toFile(),
                new TypeReference<List<Map<String, Object>>>() {})) {
            Object aliases = p.get("aliases");
            products.add(new Product(String.valueOf(p.get("code")), String.valueOf(p.get("name")),
                    aliases instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of(), p));
        }
    }

    /** 按问题中的叫法定位产品：取与名称或别名重合最长的一个。 */
    public Product find(String token) {
        return find(token, products);
    }

    /** 名称或别名与叫法完全一致时优先；其次是叫法中包含的最长名称；最后才是名称包含叫法（取最短的那个）。 */
    static Product find(String token, List<Product> all) {
        String t = token.replace(" ", "");
        Product best = null;
        int bestLen = 0;
        for (Product p : all) {
            for (String cand : concat(p.name(), p.aliases())) {
                String c = cand.replace(" ", "");
                if (c.length() >= 4 && c.equals(t)) {
                    return p;
                }
            }
        }
        for (Product p : all) {
            for (String cand : concat(p.name(), p.aliases())) {
                String c = cand.replace(" ", "");
                if (c.length() < 4) {
                    continue;
                }
                if (t.contains(c) && c.length() > bestLen) {
                    bestLen = c.length();
                    best = p;
                }
            }
        }
        if (best != null) {
            return best;
        }
        int shortest = Integer.MAX_VALUE;
        for (Product p : all) {
            for (String cand : concat(p.name(), p.aliases())) {
                String c = cand.replace(" ", "");
                // “易方达黄金ETF”是“易方达黄金ETF联接A”名称的前缀，但不是同一个产品；只有整段名称是简称的延伸时才兜底
                if (c.length() >= 4 && c.contains(t) && c.length() < shortest) {
                    shortest = c.length();
                    best = p;
                }
            }
        }
        return best;
    }

    private static List<String> concat(String name, List<String> aliases) {
        List<String> out = new ArrayList<>(aliases);
        out.add(name);
        return out;
    }

    public Object term(Product p, String key) {
        Object terms = p.raw().get("terms");
        return terms instanceof Map<?, ?> m ? m.get(key) : null;
    }

    public String customerRisk(String customerId) {
        Object c = customers.get(customerId);
        return c == null || ((Map<?, ?>) c).get("riskLevel") == null ? null
                : "R" + ((Map<?, ?>) c).get("riskLevel");
    }

    /** 某客户某只产品的浮动收益率（%），成本或市值缺失时返回 null。 */
    public Double holdingReturnPct(String customerId, String productToken) {
        Map<String, Object> h = holding(customerId, productToken);
        return h == null ? null : pct(h);
    }

    /** 某客户某只产品的成本（元）。 */
    public Double holdingCost(String customerId, String productToken) {
        Map<String, Object> h = holding(customerId, productToken);
        return h == null || !(h.get("costAmountYuan") instanceof Number n) ? null : n.doubleValue();
    }

    /** 某客户黄金类持仓的合计盈亏（元）。 */
    public Double goldPnl(String customerId) {
        double sum = 0;
        boolean any = false;
        for (Map<String, Object> h : holdings.getOrDefault(customerId, List.of())) {
            if ("GOLD".equals(h.get("assetClass")) && h.get("marketValueYuan") instanceof Number mv
                    && h.get("costAmountYuan") instanceof Number cost) {
                sum += mv.doubleValue() - cost.doubleValue();
                any = true;
            }
        }
        return any ? sum : null;
    }

    private Map<String, Object> holding(String customerId, String productToken) {
        Product p = find(productToken);
        if (p == null) {
            return null;
        }
        for (Map<String, Object> h : holdings.getOrDefault(customerId, List.of())) {
            String name = String.valueOf(h.get("productName"));
            if (concat(p.name(), p.aliases()).stream().anyMatch(a -> a.length() >= 4 && name.contains(a))) {
                return h;
            }
        }
        return null;
    }

    private static Double pct(Map<String, Object> h) {
        if (!(h.get("marketValueYuan") instanceof Number mv) || !(h.get("costAmountYuan") instanceof Number cost)
                || cost.doubleValue() == 0) {
            return null;
        }
        return (mv.doubleValue() / cost.doubleValue() - 1) * 100;
    }

    // ---------- 净值序列与独立计算 ----------

    /** 经 MCP 取净值序列（仅取原始数据），缓存。 */
    public synchronized List<double[]> nav(Product p) {
        if (navCache.containsKey(p.code())) {
            return navCache.get(p.code());
        }
        List<double[]> out = new ArrayList<>();
        try {
            Map<String, Object> r = callNav(p.name(), "2000-01-01", null);
            out.addAll(points(r));
            if (Boolean.TRUE.equals(r.get("truncated"))) {
                // 单次最多返回 400 个点（区间内最近的 400 个）。计算成立以来收益还需要成立初期的净值，
                // 用结束日期卡在成立日之后的一小段时间，取到最早的几个点。
                String establish = String.valueOf(p.raw().get("establishDate"));
                if (establish.length() == 10) {
                    out.addAll(points(callNav(p.name(), "2000-01-01",
                            LocalDate.parse(establish).plusDays(20).toString())));
                }
            }
            out.sort(Comparator.comparingDouble(a -> a[0]));
        } catch (RuntimeException e) {
            notes.add("净值获取失败 " + p.name() + ": " + e.getMessage());
        }
        navCache.put(p.code(), out);
        return out;
    }

    @SuppressWarnings("unused")
    private static final LocalDate MARKET_DATE = LocalDate.of(2026, 12, 4);

    private Map<String, Object> callNav(String product, String start, String end) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("product", product);
        args.put("start_date", start);
        if (end != null) {
            args.put("end_date", end);
        }
        return McpToolGateway.call(mcp, "product_get_nav_history", args);
    }

    @SuppressWarnings("unchecked")
    private static List<double[]> points(Map<String, Object> r) {
        List<double[]> out = new ArrayList<>();
        Object points = r.get("points");
        if (points instanceof List<?> list) {
            for (Object o : list) {
                Map<String, Object> m = (Map<String, Object>) o;
                String date = String.valueOf(m.get("date"));
                Double value = m.get("nav") instanceof Number n ? n.doubleValue() : null;
                if (value != null && date.length() == 10) {
                    // 转为 epochDay，便于按天数回溯
                    out.add(new double[] {LocalDate.parse(date).toEpochDay(), value});
                }
            }
        }
        return out;
    }

    /** 解析一个事实标记，返回回答中必须出现的数值；无法解析时返回 null 并记录说明。 */
    public Double value(String token) {
        String[] parts = token.split(":", 3);
        try {
            return switch (parts[0]) {
                case "@fee_mgmt" -> fee(find(parts[1]), "management");
                case "@fee_custody" -> fee(find(parts[1]), "custody");
                case "@ret1y" -> ret(find(parts[1]), 365);
                case "@retinc" -> ret(find(parts[1]), Integer.MAX_VALUE);
                case "@dd1y" -> maxDrawdown(find(parts[1]), 365);
                case "@nav" -> latestNav(find(parts[1]));
                case "@cost" -> holdingCost(parts[1], parts[2]);
                case "@ret" -> holdingReturnPct(parts[1], parts[2]);
                case "@gold_pnl" -> goldPnl(parts[1]);
                default -> null;
            };
        } catch (RuntimeException e) {
            notes.add("事实计算失败 " + token + ": " + e.getMessage());
            return null;
        }
    }

    public static Double fee(Product p, String key) {
        Object fees = p == null ? null : p.raw().get("fees");
        Object v = fees instanceof Map<?, ?> m ? m.get(key) : null;
        return v instanceof Number n ? n.doubleValue() : null;
    }

    public Double latestNav(Product p) {
        List<double[]> nav = nav(p);
        return nav.isEmpty() ? null : nav.get(nav.size() - 1)[1];
    }

    public Double ret(Product p, int days) {
        List<double[]> nav = nav(p);
        if (p == null || nav.size() < 2) {
            return null;
        }
        double[] last = nav.get(nav.size() - 1);
        double[] first = nav.get(0);
        for (double[] point : nav) {
            // 口径：起点取“净值日 - N 天”当日或其之前最近的一个净值日；成立以来收益的起点是首个净值日
            if (days != Integer.MAX_VALUE && point[0] <= last[0] - days) {
                first = point;
            }
        }
        return (last[1] / first[1] - 1) * 100;
    }

    /** 近 N 日最大回撤幅度（正数）。窗口内重新计算峰值。 */
    public Double maxDrawdown(Product p, int days) {
        List<double[]> nav = nav(p);
        if (p == null || nav.size() < 2) {
            return null;
        }
        double last = nav.get(nav.size() - 1)[0];
        double peak = Double.MIN_VALUE;
        double worst = 0;
        for (double[] point : nav) {
            if (point[0] < last - days) {
                continue;
            }
            peak = Math.max(peak, point[1]);
            worst = Math.min(worst, point[1] / peak - 1);
        }
        return -worst * 100;
    }

    public List<String> notes() {
        return notes;
    }

    /** 判断回答里是否出现了这个数值（允许千分位、正负号写法的差异）。 */
    public static boolean mentionsNumber(String answer, double expected, boolean signSensitive) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("-?\\d+(?:,\\d{3})*(?:\\.\\d+)?").matcher(answer);
        while (m.find()) {
            String raw = m.group();
            BigDecimal v = new BigDecimal(raw.replace(",", ""));
            boolean negative = raw.startsWith("-");
            // 不区分正负时比较幅度：回撤在回答中写作负数，在预期中记为正的幅度
            double diff = Math.abs(signSensitive ? v.doubleValue() - expected : Math.abs(v.doubleValue()) - Math.abs(expected));
            double tol = Math.abs(expected) >= 100 ? Math.abs(expected) * 1e-4 : 0.011;
            // 两侧独立计算在四舍五入的进位边界上（第三位小数恰为 5）可能各舍一边，差 0.01 属于浮点误差而非口径差异
            if (Math.abs(expected) < 100 && Math.abs(frac2(expected) - 0.5) < 1e-6) {
                tol = 0.0151;
            }
            if (diff <= tol && (!signSensitive || negative == (expected < 0) || expected == 0)) {
                return true;
            }
        }
        return false;
    }

    /** 小数点后第三位的进位位置：1.2345 返回 0.45，用于判断是否处在四舍五入的边界上。 */
    private static double frac2(double v) {
        return Math.abs(v) * 100 - Math.floor(Math.abs(v) * 100);
    }

    public static String round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
