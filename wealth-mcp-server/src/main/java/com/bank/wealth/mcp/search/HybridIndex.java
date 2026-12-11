package com.bank.wealth.mcp.search;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 知识库混合检索：关键词（{@link BM25Index}）+ 向量相似度。
 * <p>同时配置了嵌入模型并且文档向量已建立时走混合检索；否则退回纯关键词检索，
 * 此时返回结果与混合检索之前的 {@link BM25Index#search} 完全一致。
 */
public final class HybridIndex {
    private static final Logger log = LoggerFactory.getLogger(HybridIndex.class);
    /** 文档向量化每批提交的条数。 */
    private static final int DOC_BATCH = 16;
    /** 查询向量化连续失败后，暂停向量检索的时间，避免每次检索都去等待一个不可用的接口。 */
    private static final long QUERY_COOLDOWN_SECONDS = 60;

    private final BM25Index bm25;
    private final List<BM25Index.Doc> docs;
    private final Settings settings;
    private final float[][] docVectors;
    private final Map<BM25Index.Doc, Integer> indexOf = new IdentityHashMap<>();
    private volatile int vectorCount;
    private volatile long vectorDownUntil;

    /** 检索设置。embedder 为 null 时只做关键词检索。 */
    public record Settings(Embedder embedder, Path cacheFile, String cacheKey, double bm25Weight,
            double vectorWeight, double minVectorScore) {}

    public record Hit(BM25Index.Doc doc, double score, double bm25, double vector) {}

    /** retriever：hybrid（关键词 + 向量）或 bm25（仅关键词）。 */
    public record Result(List<Hit> hits, String retriever) {}

    public HybridIndex(List<BM25Index.Doc> docs, Settings settings) {
        this.docs = List.copyOf(docs);
        this.bm25 = new BM25Index(this.docs);
        this.settings = settings;
        this.docVectors = new float[this.docs.size()][];
        for (int i = 0; i < this.docs.size(); i++) {
            indexOf.put(this.docs.get(i), i);
        }
        if (settings != null && settings.embedder() != null) {
            embedDocs();
        }
    }

    /** 建立文档向量。接口调用失败时保留已成功的部分，其余文档只参与关键词检索。 */
    private void embedDocs() {
        VectorCache cache = new VectorCache(settings.cacheFile());
        Map<String, float[]> cached = cache.load(settings.cacheKey());
        List<Integer> pending = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            float[] v = cached.get(VectorCache.digest(text(docs.get(i))));
            float[] n = normalize(v);
            if (n != null) {
                docVectors[i] = n;
                vectorCount++;
            } else {
                pending.add(i);
            }
        }
        int added = 0;
        for (int from = 0; from < pending.size(); from += DOC_BATCH) {
            List<Integer> batch = pending.subList(from, Math.min(from + DOC_BATCH, pending.size()));
            List<String> texts = batch.stream().map(i -> text(docs.get(i))).toList();
            float[][] vectors;
            try {
                vectors = settings.embedder().embed(texts);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("文档向量化被中断，已向量化 {}/{}", vectorCount, docs.size());
                break;
            } catch (Embedder.Failure e) {
                log.warn("文档向量化失败，剩余 {} 条只参与关键词检索: {}", pending.size() - from, e.getMessage());
                break;
            }
            for (int k = 0; k < batch.size(); k++) {
                float[] n = normalize(vectors[k]);
                if (n == null) {
                    continue;
                }
                docVectors[batch.get(k)] = n;
                cached.put(VectorCache.digest(texts.get(k)), n);
                added++;
            }
            vectorCount += batch.size();
        }
        log.info("知识库向量索引: {} 条文档，{} 条已向量化（缓存命中 {}，本次新增 {}）", docs.size(), vectorCount,
                vectorCount - added, added);
        if (added > 0) {
            try {
                cache.save(settings.cacheKey(), cached);
            } catch (IOException e) {
                log.warn("向量缓存 {} 写入失败，下次启动将重新向量化: {}", settings.cacheFile(), e.toString());
            }
        }
    }

    public Result search(String query, int topK) {
        List<BM25Index.Hit> lexical = bm25.search(query, topK);
        float[][] q;
        if (vectorCount == 0 || topK <= 0 || (q = embedQuery(query)) == null) {
            return new Result(lexical.stream().map(h -> new Hit(h.doc(), h.score(), h.score(), 0)).toList(), "bm25");
        }
        // 两路各取更大的候选池，合并后再截取
        int pool = Math.max(topK * 4, 20);
        lexical = bm25.search(query, pool);
        // [关键词得分, 向量相似度]
        Map<Integer, double[]> cands = new HashMap<>();
        for (BM25Index.Hit h : lexical) {
            cands.put(indexOf.get(h.doc()), new double[] {h.score(), 0});
        }
        float[] qv = normalize(q[0]);
        if (qv != null) {
            for (int i = 0; i < docVectors.length; i++) {
                float[] dv = docVectors[i];
                if (dv == null || dv.length != qv.length) {
                    continue;
                }
                double cos = 0;
                for (int k = 0; k < qv.length; k++) {
                    cos += qv[k] * dv[k];
                }
                if (cos >= settings.minVectorScore()) {
                    double[] c = cands.computeIfAbsent(i, k -> new double[2]);
                    c[1] = cos;
                }
            }
        }
        double maxBm25 = lexical.isEmpty() ? 0 : lexical.get(0).score();
        List<Hit> hits = new ArrayList<>();
        for (Map.Entry<Integer, double[]> e : cands.entrySet()) {
            double b = maxBm25 > 0 ? e.getValue()[0] / maxBm25 : 0;
            double v = e.getValue()[1];
            double score = settings.bm25Weight() * b + settings.vectorWeight() * v;
            hits.add(new Hit(docs.get(e.getKey()), score, e.getValue()[0], v));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return new Result(List.copyOf(hits.subList(0, Math.min(topK, hits.size()))), "hybrid");
    }

    public int size() {
        return docs.size();
    }

    public int vectorCount() {
        return vectorCount;
    }

    /** 查询向量化失败时返回 null，本次检索退回关键词结果。 */
    private float[][] embedQuery(String query) {
        if (System.nanoTime() < vectorDownUntil) {
            return null;
        }
        try {
            return settings.embedder().embed(List.of(query));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Embedder.Failure e) {
            vectorDownUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(QUERY_COOLDOWN_SECONDS);
            log.warn("查询向量化失败，{} 秒内只做关键词检索: {}", QUERY_COOLDOWN_SECONDS, e.getMessage());
            return null;
        }
    }

    private static String text(BM25Index.Doc doc) {
        return doc.title() + "\n" + doc.text();
    }

    /** 归一化，之后点积即余弦相似度；零向量返回 null。 */
    private static float[] normalize(float[] v) {
        if (v == null) {
            return null;
        }
        double norm = 0;
        for (float x : v) {
            norm += x * x;
        }
        if (norm == 0) {
            return null;
        }
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] / Math.sqrt(norm));
        }
        return out;
    }
}
