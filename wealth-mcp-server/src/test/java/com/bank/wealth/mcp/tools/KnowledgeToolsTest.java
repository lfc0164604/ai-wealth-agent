package com.bank.wealth.mcp.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.wealth.mcp.core.ToolSupport;
import com.bank.wealth.mcp.data.MockDataRepository;
import com.bank.wealth.mcp.search.Embedder;
import com.bank.wealth.mcp.search.HybridIndex;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnowledgeToolsTest {
    @TempDir
    Path tmp;

    private static MockDataRepository repo() {
        Path data = Path.of("data");
        return new MockDataRepository(Files.isDirectory(data) ? data : Path.of("..", "data"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> call(KnowledgeTools tools, String name, Map<String, Object> args)
            throws Exception {
        ToolSupport.Definition def =
                tools.definitions().stream().filter(d -> d.name().equals(name)).findFirst().orElseThrow();
        return (Map<String, Object>) def.handler().handle(args);
    }

    @Test
    void withoutEmbedderKeywordOnly() throws Exception {
        Map<String, Object> r = call(new KnowledgeTools(repo()), "kb_search_research", Map.of("query", "黄金"));
        assertEquals("bm25", r.get("retriever"));
        assertTrue(((List<?>) r.get("hits")).size() > 0);
    }

    /** 所有文本都映射到同一个向量的嵌入器：每个片段的相似度都是 1。 */
    private static final Embedder FLAT = texts -> {
        float[][] out = new float[texts.size()][];
        for (int i = 0; i < out.length; i++) {
            out[i] = new float[] {1, 0};
        }
        return out;
    };

    @Test
    void vectorThresholdIsConfiguredPerKnowledgeBase() throws Exception {
        KnowledgeTools tools = new KnowledgeTools(repo(),
                new HybridIndex.Settings(FLAT, tmp.resolve("p.json"), "t", 0.5, 0.5, 0.5, 0, 10),
                new HybridIndex.Settings(FLAT, tmp.resolve("r.json"), "t", 0.5, 0.5, 1.5, 0, 10));
        Map<String, Object> products = call(tools, "kb_search_products", Map.of("query", "稳健"));
        assertEquals("hybrid", products.get("retriever"));
        assertFalse(((List<?>) products.get("hits")).isEmpty());

        Map<String, Object> research = call(tools, "kb_search_research", Map.of("query", "黄金"));
        assertEquals("hybrid", research.get("retriever"));
        assertTrue(((List<?>) research.get("hits")).isEmpty());
    }

    @Test
    void dateFilterAppliesToHybridHits() throws Exception {
        Embedder flat = FLAT;
        KnowledgeTools tools = new KnowledgeTools(repo(),
                new HybridIndex.Settings(flat, tmp.resolve("kb-vectors.json"), "test", 0.5, 0.5, 0.35, 0, 10));

        Map<String, Object> all = call(tools, "kb_search_research", Map.of("query", "黄金", "top_k", 300));
        assertEquals("hybrid", all.get("retriever"));
        List<Map<String, Object>> hits = (List<Map<String, Object>>) all.get("hits");
        assertTrue(hits.size() > 1);
        String latest = hits.stream()
                .map(h -> String.valueOf(((Map<?, ?>) h.get("meta")).get("published_at")))
                .max(String::compareTo).orElseThrow();

        Map<String, Object> filtered =
                call(tools, "kb_search_research", Map.of("query", "黄金", "top_k", 300, "start_date", latest));
        List<Map<String, Object>> filteredHits = (List<Map<String, Object>>) filtered.get("hits");
        long expected = hits.stream().filter(h -> latest.equals(
                String.valueOf(((Map<?, ?>) h.get("meta")).get("published_at")))).count();
        assertEquals(expected, filteredHits.size());
        assertTrue(filteredHits.size() < hits.size());
        for (Map<String, Object> h : filteredHits) {
            assertEquals(latest, String.valueOf(((Map<?, ?>) h.get("meta")).get("published_at")));
        }

        Map<String, Object> products = call(tools, "kb_search_products", Map.of("query", "稳健"));
        assertEquals("hybrid", products.get("retriever"));
    }
}
