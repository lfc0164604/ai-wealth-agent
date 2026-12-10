package com.bank.wealth.mcp.tools;

import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.core.ToolSupport.Definition;
import com.bank.wealth.mcp.core.ToolSupport.ToolError;
import com.bank.wealth.mcp.data.Customer;
import com.bank.wealth.mcp.data.MockDataRepository;
import com.bank.wealth.mcp.data.Product;
import com.bank.wealth.mcp.search.BM25Index;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 知识库检索：产品知识库（说明书 / 条款 / 策略要点）与投研知识库（资讯原文 + 研报）。 */
public final class KnowledgeTools {
    private static final int CHUNK = 450;
    private final BM25Index productIndex;
    private final BM25Index researchIndex;
    private final Map<String, Customer.ResearchReport> reportsById = new LinkedHashMap<>();

    public KnowledgeTools(MockDataRepository repo) {
        List<BM25Index.Doc> productDocs = new ArrayList<>();
        for (Product p : repo.products()) {
            if ("auto_derived".equals(p.profileSource)) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(p.name).append('。').append(typeName(p.productType)).append('。');
            if (p.strategy != null) {
                sb.append("投资策略：").append(p.strategy).append('。');
            }
            if (p.style != null) {
                sb.append("风格：").append(p.style).append('。');
            }
            if (p.trackIndex != null) {
                sb.append("跟踪指数：").append(p.trackIndex).append('。');
            }
            if (p.suitableFor != null) {
                sb.append("适合客群：").append(p.suitableFor).append('。');
            }
            p.terms.forEach((k, v) -> sb.append(k).append('：').append(v).append('。'));
            sb.append("风险等级：R").append(p.riskLevel).append('。');
            productDocs.add(new BM25Index.Doc("prod-" + p.code, p.name, sb.toString(),
                    Map.of("product_code", p.code, "doc_type", "product_profile")));
        }
        this.productIndex = new BM25Index(productDocs);

        List<BM25Index.Doc> researchDocs = new ArrayList<>();
        for (Customer.NewsArticle a : repo.news()) {
            int n = 0;
            for (String chunk : split(a.content)) {
                researchDocs.add(new BM25Index.Doc(a.id + "-c" + n++, a.title, chunk,
                        meta("doc_type", "news", "news_id", a.id, "published_at", a.publishedAt, "source", a.source,
                                "url", a.url)));
            }
        }
        for (Customer.ResearchReport r : repo.reports()) {
            reportsById.put(r.id, r);
            int n = 0;
            for (Map.Entry<String, String> sec : r.sections.entrySet()) {
                researchDocs.add(new BM25Index.Doc("report-" + r.id + "-s" + n++, r.title + " · " + sec.getKey(),
                        sec.getValue(), meta("doc_type", "research_report", "report_id", r.id,
                                "published_at", r.publishedAt)));
            }
        }
        this.researchIndex = new BM25Index(researchDocs);
    }

    /** 元数据允许字段缺失（例如资讯没有原文链接），不能用不允许 null 的不可变 Map。 */
    private static Map<String, Object> meta(String... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1] == null ? "" : kv[i + 1]);
        }
        return m;
    }

    public List<Definition> definitions() {
        return List.of(
                new Definition("kb_search_products",
                        "检索产品知识库（基金合同要点、产品说明书、保险条款、投资策略与风险揭示）。返回相关片段及对应产品代码，"
                                + "回答条款、投资范围、保障责任等问题时必须调用。",
                        Map.of("query", ToolSupport.prop("string", "检索问题或关键词"),
                                "top_k", ToolSupport.prop("integer", "可选，返回条数，默认 5")),
                        List.of("query"), this::searchProducts),
                new Definition("kb_search_research",
                        "检索投研知识库（市场资讯原文与研究报告）。返回片段、来源、发布时间和原文链接，回答市场观点类问题时应调用并在回答中标注来源。",
                        Map.of("query", ToolSupport.prop("string", "检索问题或关键词"),
                                "top_k", ToolSupport.prop("integer", "可选，返回条数，默认 5"),
                                "start_date", ToolSupport.prop("string", "可选，发布时间下限 yyyy-MM-dd"),
                                "end_date", ToolSupport.prop("string", "可选，发布时间上限 yyyy-MM-dd")),
                        List.of("query"), this::searchResearch),
                new Definition("research_report_get",
                        "按编号解析一份研究报告，返回摘要、各章节正文、引用来源和风险提示。",
                        Map.of("report_id", ToolSupport.prop("string", "研报编号，如 RPT-001")),
                        List.of("report_id"), this::report));
    }

    private Object searchProducts(Map<String, Object> args) throws ToolError {
        int topK = ToolSupport.intArg(args, "top_k", 5);
        List<Map<String, Object>> hits = new ArrayList<>();
        for (BM25Index.Hit h : productIndex.search(ToolSupport.required(args, "query"), topK)) {
            hits.add(ToolSupport.obj("chunk_id", h.doc().id(), "title", h.doc().title(), "text", h.doc().text(),
                    "score", Math.round(h.score() * 100d) / 100d, "meta", h.doc().meta()));
        }
        return ToolSupport.obj("query", ToolSupport.str(args, "query"), "hits", hits, "index", "product_kb",
                "index_size", productIndex.size(), "data_source", "MOCK_TEST_DATASET");
    }

    private Object searchResearch(Map<String, Object> args) throws ToolError {
        int topK = ToolSupport.intArg(args, "top_k", 5);
        String start = ToolSupport.str(args, "start_date");
        String end = ToolSupport.str(args, "end_date");
        List<Map<String, Object>> hits = new ArrayList<>();
        for (BM25Index.Hit h : researchIndex.search(ToolSupport.required(args, "query"), Math.max(topK * 4, 20))) {
            String published = String.valueOf(h.doc().meta().get("published_at"));
            if (start != null && published.compareTo(start) < 0) {
                continue;
            }
            if (end != null && published.compareTo(end + "z") > 0) {
                continue;
            }
            hits.add(ToolSupport.obj("chunk_id", h.doc().id(), "title", h.doc().title(), "text", h.doc().text(),
                    "score", Math.round(h.score() * 100d) / 100d, "meta", h.doc().meta()));
            if (hits.size() >= topK) {
                break;
            }
        }
        return ToolSupport.obj("query", ToolSupport.str(args, "query"), "hits", hits, "index", "research_kb",
                "index_size", researchIndex.size(), "data_source", "MOCK_TEST_DATASET");
    }

    private Object report(Map<String, Object> args) throws ToolError {
        String id = ToolSupport.required(args, "report_id");
        Customer.ResearchReport r = reportsById.get(id);
        if (r == null) {
            throw new ToolError("report_not_found", "未找到研究报告: " + id);
        }
        return ToolSupport.obj("report_id", r.id, "title", r.title, "author", r.author, "published_at", r.publishedAt,
                "tags", r.tags, "summary", r.summary, "sections", r.sections, "citations", r.citations,
                "risks", r.risks, "data_source", "MOCK_TEST_DATASET");
    }

    static List<String> split(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String[] paras = text.split("\n");
        StringBuilder cur = new StringBuilder();
        for (String para : paras) {
            if (cur.length() + para.length() + 1 > CHUNK && cur.length() > 0) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            }
            cur.append(para).append('\n');
        }
        if (cur.length() > 0) {
            out.add(cur.toString().trim());
        }
        return out;
    }

    private static String typeName(String t) {
        return switch (t) {
            case "FUND" -> "基金产品";
            case "WEALTH" -> "银行理财产品";
            case "INSURANCE" -> "保险产品";
            default -> String.valueOf(t);
        };
    }
}
