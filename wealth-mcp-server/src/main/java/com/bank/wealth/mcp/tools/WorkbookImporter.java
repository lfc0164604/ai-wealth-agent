package com.bank.wealth.mcp.tools;

import com.bank.wealth.mcp.data.Customer;
import com.bank.wealth.mcp.data.Product;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一次性导入工具：把测试题工作簿导出的 TSV（data/raw/holdings.tsv、news.tsv）转成 MCP 服务使用的 JSON。
 *
 * <pre>
 * mvn -q -pl wealth-mcp-server compile exec:java -Dexec.mainClass=com.bank.wealth.mcp.tools.WorkbookImporter
 * </pre>
 * customers.json 的风险等级来自测试集客户编号约定（test-rX-YY），已在 risk_level_source 中注明，仅限测试环境使用。
 */
public final class WorkbookImporter {
    private static final ObjectMapper M = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final Pattern RISK_ID = Pattern.compile("^test-r([1-5])-\\d+$");
    private static final Pattern URL_DATE = Pattern.compile("(20\\d{2})[-/]?(\\d{2})[-/]?(\\d{2})");
    private static final Pattern CN_DATE = Pattern.compile("(\\d{1,2})月(\\d{1,2})日");

    private WorkbookImporter() {}

    public static void main(String[] args) throws Exception {
        Path raw = Path.of(args.length > 0 ? args[0] : "data/raw").toAbsolutePath().normalize();
        Path out = Path.of(args.length > 1 ? args[1] : "data").toAbsolutePath().normalize();
        Files.createDirectories(out);

        // ---------- 持仓 ----------
        List<Map<String, String>> rows = readTsv(raw.resolve("holdings.tsv"));
        List<Customer.Holding> holdings = new ArrayList<>();
        Map<String, Product> auto = new LinkedHashMap<>();
        Map<String, Integer> ages = Map.ofEntries(Map.entry("test-r2-01", 32), Map.entry("test-r2-02", 35),
                Map.entry("test-r2-03", 38), Map.entry("test-r4-01", 40), Map.entry("test-r4-02", 42),
                Map.entry("test-r4-03", 45), Map.entry("test-r3-01", 46), Map.entry("test-r3-02", 48),
                Map.entry("test-r3-03", 50), Map.entry("test-r1-01", 58), Map.entry("test-r1-02", 52),
                Map.entry("test-r1-03", 55), Map.entry("test-r5-01", 36), Map.entry("test-r5-02", 39),
                Map.entry("test-r5-03", 43));
        TreeMap<String, Customer> customers = new TreeMap<>();
        for (Map<String, String> r : rows) {
            Customer.Holding x = new Customer.Holding();
            x.userId = r.get("user_id");
            x.productCode = r.get("product_code");
            x.productName = r.get("product_name");
            x.assetClass = r.get("asset_class");
            x.productType = r.get("product_type");
            x.marketValueYuan = dbl(r.get("market_value_yuan"));
            x.costAmountYuan = dbl(r.get("cost_amount_yuan"));
            Double risk = dbl(r.get("risk_level"));
            x.riskLevel = risk == null ? null : risk.intValue();
            holdings.add(x);
            if (!customers.containsKey(x.userId)) {
                Customer c = new Customer();
                c.customerId = x.userId;
                c.name = "客户" + x.userId;
                Matcher m = RISK_ID.matcher(x.userId);
                if (m.matches()) {
                    c.riskLevel = Integer.parseInt(m.group(1));
                    c.riskProfile = riskProfile(c.riskLevel);
                    c.riskLevelSource = "user_id_convention(test_only)";
                } else {
                    c.riskLevel = null;
                    c.riskProfile = null;
                    c.riskLevelSource = "missing";
                }
                c.age = ages.getOrDefault(x.userId, 40 + Math.floorMod(x.userId.hashCode(), 30));
                customers.put(x.userId, c);
            }
            // 未人工核对档案的持仓产品：按名称规则派生一份档案，风险等级与资产大类以持仓表为准。
            Product p = new Product();
            p.code = x.productCode;
            p.name = x.productName;
            p.productType = x.productType;
            p.assetClass = x.assetClass;
            p.riskLevel = x.riskLevel;
            p.profileSource = "auto_derived";
            p.manager = "（测试数据，未维护）";
            p.establishDate = "2018-06-29";
            p.nav.seed = x.productCode.hashCode();
            tune(p);
            auto.putIfAbsent(p.code, p);
        }
        write(out.resolve("holdings.json"), holdings);
        write(out.resolve("customers.json"), new ArrayList<>(customers.values()));
        write(out.resolve("products_auto.json"), new ArrayList<>(auto.values()));

        // ---------- 资讯 ----------
        List<Customer.NewsArticle> news = new ArrayList<>();
        for (Map<String, String> r : readTsv(raw.resolve("news.tsv"))) {
            String text = r.get("原文");
            Customer.NewsArticle a = new Customer.NewsArticle();
            a.id = "news-" + r.get("序号");
            int split = text.indexOf(" /  / ");
            a.title = split > 0 ? text.substring(0, split).trim() : text.substring(0, Math.min(30, text.length()));
            a.content = (split > 0 ? text.substring(split + 6) : "").replace(" /  / ", "\n\n").replace(" / ", "")
                    .trim();
            a.url = r.get("原文链接");
            Matcher u = URL_DATE.matcher(a.url == null ? "" : a.url);
            if (u.find()) {
                a.publishedAt = u.group(1) + "-" + u.group(2) + "-" + u.group(3);
            } else {
                Matcher c = CN_DATE.matcher(a.content);
                a.publishedAt = c.find() ? String.format("2026-%02d-%02d", Integer.parseInt(c.group(1)),
                        Integer.parseInt(c.group(2))) : null;
            }
            a.source = host(a.url);
            news.add(a);
        }
        write(out.resolve("news.json"), news);

        // ---------- 资产走势（最近 120 个交易日，确定性生成） ----------
        Map<String, List<double[]>> trends = new LinkedHashMap<>();
        trends.put("bond", trend(2431.60, 0.00012, 0.0012, 11));
        trends.put("gold", trend(765.20, 0.00042, 0.0090, 22));
        trends.put("equity", trend(4612.35, 0.00015, 0.0105, 33));
        trends.put("dollar", trend(99.85, -0.00018, 0.0026, 44));
        write(out.resolve("trends.json"), trends);
        System.out.println("imported: holdings=" + holdings.size() + " customers=" + customers.size() + " auto_products="
                + auto.size() + " news=" + news.size() + " -> " + out);
    }

    private static void tune(Product p) {
        String n = MockDataLite.normalize(p.name);
        if (p.assetClass == null) {
            if (n.contains("货币")) {
                p.assetClass = "CASH";
            } else if (n.contains("寿险") || n.contains("年金") || n.contains("保险")) {
                p.assetClass = "INSURANCE";
            } else if (n.contains("黄金") || n.contains("上海金")) {
                p.assetClass = "GOLD";
            } else if (n.contains("债") || n.contains("同业存单") || "WEALTH".equals(p.productType)) {
                p.assetClass = "FIXED_INCOME";
            } else {
                p.assetClass = "EQUITY";
            }
        }
        if ("CASH".equals(p.assetClass)) {
            p.cashYield7d = 1.0 + (Math.floorMod(p.code.hashCode(), 80) / 100d);
            p.nav.annualDrift = 0;
            p.nav.annualVol = 0;
        } else if ("FIXED_INCOME".equals(p.assetClass)) {
            p.nav.annualDrift = 0.025 + Math.floorMod(p.code.hashCode(), 30) / 1000d;
            p.nav.annualVol = 0.012;
        } else if ("GOLD".equals(p.assetClass)) {
            p.nav.annualDrift = 0.14;
            p.nav.annualVol = 0.16;
        } else if ("INSURANCE".equals(p.assetClass)) {
            p.nav.annualDrift = 0.025;
            p.nav.annualVol = 0.001;
        } else {
            p.nav.annualDrift = 0.06;
            p.nav.annualVol = 0.22;
        }
        if (n.contains("理财")) {
            if (n.matches(".*(日开|时时付|现金管理|天天利|灵动).*")) {
                p.cashYield7d = 1.2 + (Math.floorMod(p.code.hashCode(), 90) / 100d);
                p.nav.annualDrift = 0;
                p.nav.annualVol = 0;
            }
            p.manager = p.name.contains("农银") ? "农银理财" : p.name.contains("兴银") ? "兴银理财"
                    : p.name.contains("光大") ? "光大理财" : p.name.contains("华夏") ? "华夏理财"
                    : p.name.contains("恒丰") ? "恒丰理财" : p.name.contains("苏银") ? "苏银理财"
                    : p.name.contains("法巴") ? "法巴农银理财" : "（测试数据，未维护）";
            p.terms.put("product_type_detail", "固定收益类");
            p.terms.put("investment_scope", "主要投资于存款、债券、同业存单等固定收益类资产，具体以产品说明书为准");
            p.terms.put("performance_basis", "业绩比较基准不是预期收益率，不代表产品的未来表现和实际收益");
            p.scaleYi = 5 + Math.floorMod(p.code.hashCode(), 900) / 10d;
        }
        if ("INSURANCE".equals(p.assetClass)) {
            p.manager = p.name.substring(0, Math.min(4, p.name.length()));
            p.terms.put("coverage", n.contains("年金") ? "年金给付、身故保险金" : n.contains("两全") ? "满期保险金、身故保险金"
                    : "身故保险金" + (n.contains("分红") ? "及红利分配（红利不保证）" : ""));
            p.terms.put("payment_methods", List.of("一次性交付", "分期交付"));
            p.terms.put("note", "保障责任以保险条款为准，分红水平不保证");
            p.scaleYi = 20 + Math.floorMod(p.code.hashCode(), 300) / 10d;
        }
        if ("FUND".equals(p.productType) && !"CASH".equals(p.assetClass)) {
            p.manager = p.name.substring(0, Math.min(4, p.name.length()));
        }
    }

    /** 自 {@code end} 起向前回溯 120 个交易日，按日漂移与波动生成序列，终点对齐给定水平。 */
    static List<double[]> trend(double endLevel, double dailyDrift, double dailyVol, long seed) {
        java.time.LocalDate end = java.time.LocalDate.of(2026, 12, 4);
        List<java.time.LocalDate> dates = new ArrayList<>();
        for (java.time.LocalDate d = end; dates.size() < 120; d = d.minusDays(1)) {
            if (d.getDayOfWeek() != java.time.DayOfWeek.SATURDAY && d.getDayOfWeek() != java.time.DayOfWeek.SUNDAY) {
                dates.add(d);
            }
        }
        java.util.Collections.reverse(dates);
        java.util.random.RandomGenerator rng =
                java.util.random.RandomGeneratorFactory.of("L128X1024MixRandom").create(seed);
        List<double[]> raw = new ArrayList<>();
        double v = 1.0;
        for (int i = 0; i < dates.size(); i++) {
            raw.add(new double[] {dates.get(i).toEpochDay(), v});
            v *= 1 + dailyDrift + dailyVol * rng.nextGaussian();
        }
        double scale = endLevel / raw.get(raw.size() - 1)[1];
        List<double[]> out = new ArrayList<>();
        for (double[] pt : raw) {
            out.add(new double[] {pt[0], Math.round(pt[1] * scale * 10000d) / 10000d});
        }
        return out;
    }

    private static String riskProfile(int level) {
        return switch (level) {
            case 1 -> "保守型";
            case 2 -> "稳健型";
            case 3 -> "平衡型";
            case 4 -> "成长型";
            default -> "进取型";
        };
    }

    static String host(String url) {
        if (url == null) {
            return null;
        }
        try {
            return new java.net.URI(url.trim()).getHost();
        } catch (java.net.URISyntaxException | IllegalArgumentException e) {
            return null;
        }
    }

    static Double dbl(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 首列是 Excel 行号，第二列起为表头；空单元格以空串占位。 */
    static List<Map<String, String>> readTsv(Path p) throws IOException {
        List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
        String[] header = lines.get(0).split("\t", -1);
        List<Map<String, String>> out = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String[] cells = lines.get(i).split("\t", -1);
            Map<String, String> m = new LinkedHashMap<>();
            for (int c = 1; c < header.length; c++) {
                m.put(header[c].trim(), c < cells.length ? cells[c].trim() : "");
            }
            out.add(m);
        }
        return out;
    }

    static void write(Path path, Object value) throws IOException {
        Files.writeString(path, M.writeValueAsString(value), StandardCharsets.UTF_8);
    }

    private static final class MockDataLite {
        static String normalize(String s) {
            return s == null ? "" : s.toLowerCase(Locale.ROOT);
        }
    }
}
