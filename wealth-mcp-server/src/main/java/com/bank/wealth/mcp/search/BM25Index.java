package com.bank.wealth.mcp.search;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 轻量中文检索：字符二元切分 + BM25。生产环境可替换为向量库 + 关键词混合检索，接口（{@link BM25Index#search}）不变。
 */
public final class BM25Index {
    public record Doc(String id, String title, String text, Map<String, Object> meta) {}

    public record Hit(Doc doc, double score) {}

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    private final List<Doc> docs;
    private final Map<String, List<int[]>> postings = new HashMap<>();
    private final double[] lengths;
    private final double avgLength;

    public BM25Index(List<Doc> docs) {
        this.docs = List.copyOf(docs);
        this.lengths = new double[docs.size()];
        double total = 0;
        for (int i = 0; i < this.docs.size(); i++) {
            List<String> terms = tokenize(this.docs.get(i).title + " " + this.docs.get(i).text);
            lengths[i] = terms.size();
            total += lengths[i];
            Map<String, Integer> tf = new HashMap<>();
            for (String t : terms) {
                tf.merge(t, 1, Integer::sum);
            }
            for (Map.Entry<String, Integer> e : tf.entrySet()) {
                postings.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(new int[] {i, e.getValue()});
            }
        }
        avgLength = this.docs.isEmpty() ? 1 : total / this.docs.size();
    }

    public static List<String> tokenize(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder word = new StringBuilder();
        List<String> words = new ArrayList<>();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                word.append(c);
            } else {
                if (word.length() > 0) {
                    words.add(word.toString());
                    word.setLength(0);
                }
            }
        }
        if (word.length() > 0) {
            words.add(word.toString());
        }
        for (String w : words) {
            boolean cjk = w.codePoints().anyMatch(cp -> cp >= 0x4E00 && cp <= 0x9FFF);
            if (!cjk) {
                out.add(w);
            } else {
                if (w.length() == 1) {
                    out.add(w);
                }
                for (int i = 0; i + 1 < w.length(); i++) {
                    out.add(w.substring(i, i + 2));
                }
            }
        }
        return out;
    }

    public List<Hit> search(String query, int topK) {
        List<String> terms = tokenize(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        Map<Integer, Double> scores = new HashMap<>();
        Set<String> uniq = Set.copyOf(terms);
        int n = docs.size();
        for (String t : uniq) {
            List<int[]> plist = postings.get(t);
            if (plist == null) {
                continue;
            }
            double idf = Math.log(1 + (n - plist.size() + 0.5) / (plist.size() + 0.5));
            for (int[] pe : plist) {
                double tf = pe[1];
                double denom = tf + K1 * (1 - B + B * lengths[pe[0]] / avgLength);
                scores.merge(pe[0], idf * tf * (K1 + 1) / denom, Double::sum);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<Integer, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> new Hit(docs.get(e.getKey()), e.getValue()))
                .toList();
    }

    public int size() {
        return docs.size();
    }
}
