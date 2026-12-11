package com.bank.wealth.mcp.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HybridIndexTest {
    @TempDir
    Path tmp;

    private static final List<List<String>> GROUPS = List.of(List.of("黄金", "贵金属"), List.of("半导体", "芯片"));

    /** 关键词组向量化：文本含某组的任一词，就在对应维度记 1，同组词的向量完全相同。 */
    static final class KeywordEmbedder implements Embedder {
        int docCalls;
        int queryCalls;
        boolean fail;

        @Override
        public float[][] embed(List<String> texts) throws Failure {
            boolean failing = fail;
            if (texts.size() > 1) {
                docCalls++;
            } else {
                queryCalls++;
            }
            if (failing) {
                throw new Failure("模拟嵌入接口不可用");
            }
            float[][] out = new float[texts.size()][];
            for (int i = 0; i < out.length; i++) {
                out[i] = new float[GROUPS.size()];
                for (int g = 0; g < GROUPS.size(); g++) {
                    for (String w : GROUPS.get(g)) {
                        if (texts.get(i).contains(w)) {
                            out[i][g] = 1;
                        }
                    }
                }
            }
            return out;
        }
    }

    private static List<BM25Index.Doc> docs() {
        return List.of(
                new BM25Index.Doc("a", "金价", "美联储降息预期升温，黄金价格有望走强。", Map.of()),
                new BM25Index.Doc("b", "芯片", "先进制程产能紧张，半导体设备订单增加。", Map.of()),
                new BM25Index.Doc("c", "理财", "固定收益类理财产品净值回撤。", Map.of()));
    }

    private static HybridIndex.Settings settings(KeywordEmbedder embedder, Path cache, String key) {
        return new HybridIndex.Settings(embedder, cache, key, 0.5, 0.5, 0.35, 0, 10);
    }

    @Test
    void withoutEmbedderResultsEqualBm25() {
        HybridIndex index = new HybridIndex(docs(), null);
        HybridIndex.Result r = index.search("黄金价格", 5);
        assertEquals("bm25", r.retriever());
        List<BM25Index.Hit> bm25 = new BM25Index(docs()).search("黄金价格", 5);
        assertEquals(bm25.get(0).doc().id(), r.hits().get(0).doc().id());
        assertEquals(bm25.get(0).score(), r.hits().get(0).score());
        assertEquals(0, index.vectorCount());
    }

    @Test
    void hybridFindsDocWithoutLexicalOverlap() {
        KeywordEmbedder embedder = new KeywordEmbedder();
        HybridIndex index = new HybridIndex(docs(), settings(embedder, tmp.resolve("kb-vectors.json"), "k"));
        assertEquals(3, index.vectorCount());
        // “贵金属最近的走势”与文档没有共同的关键词，纯关键词检索返回空
        assertTrue(new BM25Index(docs()).search("贵金属最近的走势", 5).isEmpty());

        HybridIndex.Result r = index.search("贵金属最近的走势", 5);
        assertEquals("hybrid", r.retriever());
        assertEquals("a", r.hits().get(0).doc().id());
        assertEquals(0, r.hits().get(0).bm25());
        assertEquals(1.0, r.hits().get(0).vector(), 1e-6);
    }

    @Test
    void vectorThresholdAlsoAppliesToKeywordHits() {
        // “理财净值回撤”只靠关键词命中文档 c（相似度为 0），低于阈值后不返回
        HybridIndex loose = new HybridIndex(docs(),
                new HybridIndex.Settings(new KeywordEmbedder(), tmp.resolve("v1.json"), "k", 0.5, 0.5, 0, 0, 10));
        assertEquals(List.of("c"), loose.search("贵金属 理财净值回撤", 5).hits().stream()
                .filter(h -> h.doc().id().equals("c")).map(h -> h.doc().id()).toList());

        HybridIndex strict = new HybridIndex(docs(),
                new HybridIndex.Settings(new KeywordEmbedder(), tmp.resolve("v2.json"), "k", 0.5, 0.5, 0.5, 0, 10));
        assertTrue(strict.search("贵金属 理财净值回撤", 5).hits().stream().noneMatch(h -> h.doc().id().equals("c")));
        assertEquals("a", strict.search("黄金价格", 5).hits().get(0).doc().id(), "相似度足够的关键词命中照常返回");
    }

    @Test
    void strongKeywordHitIsExemptFromVectorThreshold() {
        // 文档 c 只靠关键词命中、相似度为 0：关键词得分达到强命中的门槛时照常返回，否则被阈值过滤
        String query = "贵金属 固定收益类理财产品净值回撤";
        HybridIndex exempt = new HybridIndex(docs(),
                new HybridIndex.Settings(new KeywordEmbedder(), tmp.resolve("v1.json"), "k", 0.5, 0.5, 0.5, 0, 0.01));
        HybridIndex strict = new HybridIndex(docs(),
                new HybridIndex.Settings(new KeywordEmbedder(), tmp.resolve("v2.json"), "k", 0.5, 0.5, 0.5, 0, 100));
        assertEquals(List.of("c"), exempt.search(query, 5).hits().stream()
                .filter(h -> h.doc().id().equals("c")).map(h -> h.doc().id()).toList());
        assertTrue(strict.search(query, 5).hits().stream().noneMatch(h -> h.doc().id().equals("c")));
    }

    @Test
    void keywordHitsBelowScoreFloorAreDropped() {
        // 文档向量化全部失败，只做关键词检索：门槛为 0 时能查到，门槛很高时视为没有命中
        KeywordEmbedder embedder = new KeywordEmbedder();
        embedder.fail = true;
        HybridIndex low = new HybridIndex(docs(),
                new HybridIndex.Settings(embedder, tmp.resolve("v1.json"), "k", 0.5, 0.5, 0.5, 0, 10));
        HybridIndex high = new HybridIndex(docs(),
                new HybridIndex.Settings(embedder, tmp.resolve("v2.json"), "k", 0.5, 0.5, 0.5, 100, 100));
        assertEquals("a", low.search("黄金价格", 5).hits().get(0).doc().id());
        assertTrue(high.search("黄金价格", 5).hits().isEmpty());
    }

    @Test
    void unrelatedQueryReturnsNothing() {
        HybridIndex index = new HybridIndex(docs(), settings(new KeywordEmbedder(), tmp.resolve("v.json"), "k"));
        HybridIndex.Result r = index.search("信用卡积分怎么兑换", 5);
        assertEquals("hybrid", r.retriever());
        assertTrue(r.hits().isEmpty());
    }

    @Test
    void docHitByBothChannelsRanksAboveVectorOnlyHit() {
        HybridIndex index = new HybridIndex(docs(), settings(new KeywordEmbedder(), tmp.resolve("v.json"), "k"));
        // “芯片订单”关键词和向量都命中文档 b；“贵金属”只通过向量命中文档 a，排在其后
        HybridIndex.Result r = index.search("贵金属 芯片订单", 5);
        assertEquals(List.of("b", "a"), r.hits().stream().map(h -> h.doc().id()).toList());
        assertTrue(r.hits().get(0).bm25() > 0 && r.hits().get(0).vector() > 0);
        assertEquals(0, r.hits().get(1).bm25());
        assertTrue(r.hits().get(0).score() > r.hits().get(1).score());
    }

    @Test
    void queryFailureFallsBackToKeywordAndCoolsDown() throws Exception {
        KeywordEmbedder embedder = new KeywordEmbedder();
        HybridIndex index = new HybridIndex(docs(), settings(embedder, tmp.resolve("v.json"), "k"));
        embedder.fail = true;
        int before = embedder.queryCalls;

        HybridIndex.Result r = index.search("黄金", 5);
        assertEquals("bm25", r.retriever());
        assertEquals("a", r.hits().get(0).doc().id());
        assertEquals(before + 1, embedder.queryCalls);

        index.search("黄金", 5);
        assertEquals(before + 1, embedder.queryCalls, "冷却期内不再调用嵌入接口");
    }

    @Test
    void docEmbeddingFailureLeavesKeywordSearch() {
        KeywordEmbedder embedder = new KeywordEmbedder();
        embedder.fail = true;
        HybridIndex index = new HybridIndex(docs(), settings(embedder, tmp.resolve("v.json"), "k"));
        assertEquals(0, index.vectorCount());
        assertEquals("bm25", index.search("黄金", 5).retriever());
    }

    @Test
    void vectorsAreCachedAndReusedUntilModelChanges() {
        Path cache = tmp.resolve("kb-vectors.json");
        KeywordEmbedder first = new KeywordEmbedder();
        new HybridIndex(docs(), settings(first, cache, "embedding-3:1024"));
        assertEquals(1, first.docCalls);

        KeywordEmbedder second = new KeywordEmbedder();
        HybridIndex rebuilt = new HybridIndex(docs(), settings(second, cache, "embedding-3:1024"));
        assertEquals(0, second.docCalls, "重启后全部命中缓存");
        assertEquals(3, rebuilt.vectorCount());
        assertEquals("hybrid", rebuilt.search("贵金属", 5).retriever());

        KeywordEmbedder third = new KeywordEmbedder();
        new HybridIndex(docs(), settings(third, cache, "embedding-3:2048"));
        assertEquals(1, third.docCalls, "换了模型或维度后重新向量化");
    }
}
