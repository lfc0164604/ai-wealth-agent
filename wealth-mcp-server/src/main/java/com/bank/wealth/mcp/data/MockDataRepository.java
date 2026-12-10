package com.bank.wealth.mcp.data;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 测试数据仓储。生产环境对应“客户持仓服务 / 产品主数据中心 / 行情服务 / 资讯服务”的后端数据源，
 * 本类仅以文件替换这些外部依赖，接口形状保持不变。
 */
public class MockDataRepository {
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    private final Path dataDir;
    private final Map<String, Product> productsByCode = new LinkedHashMap<>();
    private final Map<String, Customer> customersById = new LinkedHashMap<>();
    private final List<Customer.Holding> holdings = new ArrayList<>();
    private final List<Customer.NewsArticle> news = new ArrayList<>();
    private final List<Customer.IndexQuote> quotes = new ArrayList<>();
    private final List<Customer.ResearchReport> reports = new ArrayList<>();
    private final Map<String, List<double[]>> navCache = new ConcurrentHashMap<>();
    private final Map<String, List<double[]>> trends = new LinkedHashMap<>();

    public MockDataRepository(Path dataDir) {
        this.dataDir = dataDir;
        loadFile("products.json", new TypeReference<List<Product>>() {}, list -> list.forEach(p -> productsByCode.put(p.code, p)));
        // 按持仓自动派生的产品档案：仅当人工核对过的档案中没有同一代码时才纳入。
        loadFile("products_auto.json", new TypeReference<List<Product>>() {},
                list -> list.forEach(p -> productsByCode.putIfAbsent(p.code, p)));
        loadFile("customers.json", new TypeReference<List<Customer>>() {}, list -> list.forEach(c -> customersById.put(c.customerId, c)));
        loadFile("holdings.json", new TypeReference<List<Customer.Holding>>() {}, holdings::addAll);
        loadFile("news.json", new TypeReference<List<Customer.NewsArticle>>() {}, news::addAll);
        loadFile("index_quotes.json", new TypeReference<List<Customer.IndexQuote>>() {}, quotes::addAll);
        loadFile("research_reports.json", new TypeReference<List<Customer.ResearchReport>>() {}, reports::addAll);
        loadFile("trends.json", new TypeReference<Map<String, List<double[]>>>() {}, trends::putAll);
    }

    private <T> void loadFile(String file, TypeReference<T> type, java.util.function.Consumer<T> sink) {
        Path p = dataDir.resolve(file);
        if (!Files.exists(p)) {
            throw new IllegalStateException("测试数据文件缺失: " + p.toAbsolutePath());
        }
        try {
            sink.accept(MAPPER.readValue(p.toFile(), type));
        } catch (IOException e) {
            throw new IllegalStateException("测试数据文件解析失败: " + p, e);
        }
    }

    public Path dataDir() {
        return dataDir;
    }

    // ---------- 产品 ----------

    public List<Product> products() {
        return new ArrayList<>(productsByCode.values());
    }

    /** 依次按产品代码、全称、别名、归一化名称匹配，返回得分最高者。 */
    public Optional<Product> findProduct(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        String k = key.trim();
        Product byCode = productsByCode.get(k);
        if (byCode != null) {
            return Optional.of(byCode);
        }
        String nk = normalize(k);
        Product best = null;
        int bestScore = 0;
        for (Product p : productsByCode.values()) {
            int score = score(nk, p);
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        return Optional.ofNullable(best);
    }

    public List<Product> searchProducts(String query) {
        String nq = normalize(query);
        List<Map.Entry<Product, Integer>> scored = new ArrayList<>();
        for (Product p : productsByCode.values()) {
            int s = score(nq, p);
            if (s > 0) {
                scored.add(Map.entry(p, s));
            }
        }
        scored.sort(Map.Entry.<Product, Integer>comparingByValue().reversed());
        return scored.stream().limit(8).map(Map.Entry::getKey).toList();
    }

    private static int score(String nq, Product p) {
        int best = 0;
        String pn = normalize(p.name);
        if (!pn.isEmpty() && (nq.contains(pn) || pn.contains(nq))) {
            best = Math.max(best, nq.length() >= 6 && nq.equals(pn) ? 100 : 60);
        }
        for (String a : p.aliases) {
            String na = normalize(a);
            if (!na.isEmpty() && (nq.contains(na) || na.contains(nq))) {
                best = Math.max(best, nq.equals(na) ? 100 : 60);
            }
        }
        return best;
    }

    /** 去掉空白与常见后缀括注，便于全称与简称之间做包含匹配。 */
    public static String normalize(String s) {
        if (s == null) {
            return "";
        }
        String x = s.replaceAll("[\\s\\u3000]", "")
                .replace('（', '(').replace('）', ')').replace('，', ',').replace('“', '"').replace('”', '"')
                .toLowerCase(Locale.ROOT);
        return x;
    }

    /** 持仓表里的产品全称对应的档案，找不到时返回空。 */
    public Optional<Product> byHoldingName(String productName) {
        return findProduct(productName);
    }

    // ---------- 净值 ----------

    public List<double[]> navSeries(Product p) {
        return navCache.computeIfAbsent(p.code, c -> NavGenerator.generate(p));
    }

    // ---------- 客户 ----------

    public Optional<Customer> findCustomer(String customerId) {
        return Optional.ofNullable(customersById.get(customerId));
    }

    public List<Customer.Holding> holdings(String customerId) {
        return holdings.stream().filter(h -> customerId.equals(h.userId)).toList();
    }

    public List<String> customerIds() {
        return new ArrayList<>(customersById.keySet());
    }

    // ---------- 资讯与研报 ----------

    public List<Customer.NewsArticle> news() {
        return List.copyOf(news);
    }

    public List<Customer.ResearchReport> reports() {
        return List.copyOf(reports);
    }

    public Optional<Customer.ResearchReport> report(String id) {
        return reports.stream().filter(r -> r.id.equals(id)).findFirst();
    }

    // ---------- 行情 ----------

    public List<Customer.IndexQuote> quotes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.copyOf(quotes);
        }
        return quotes.stream().filter(q -> codes.contains(q.code)).toList();
    }

    /** asset：bond / gold / equity / dollar，返回最近 N 个交易日的 [epochDay, 数值]。 */
    public List<double[]> trend(String asset, Integer days) {
        List<double[]> all = trends.get(asset);
        if (all == null) {
            return List.of();
        }
        int n = days == null ? all.size() : Math.min(days, all.size());
        return List.copyOf(all.subList(all.size() - n, all.size()));
    }

    public List<String> trendAssets() {
        return new ArrayList<>(trends.keySet());
    }

    public static Comparator<Customer.Holding> holdingOrder() {
        return Comparator.comparing((Customer.Holding h) -> h.marketValueYuan == null ? 0 : h.marketValueYuan,
                Comparator.reverseOrder());
    }
}
