package com.bank.wealth.eval;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 一条评测用例：来自测试题集或补充用例，附人工标注的预期行为、意图、工具调用与事实。 */
public record GoldCase(String id, String session, String behavior, List<String> intents, List<List<List<String>>> mustCall,
        List<String> neverCall, List<String> expect, List<String> forbid, boolean humanReview, String question,
        String category) {

    public static GoldCase parse(String line, Map<String, String> questions, Map<String, String> categories) {
        String[] f = line.split("\\|", -1);
        if (f.length < 9) {
            throw new IllegalArgumentException("评测用例字段至少 9 个: " + line);
        }
        // 禁用表述列允许用 | 写“任一命中即算失败”，因此列数不固定：前 7 列固定，末两列固定为复核标记与问题。
        // 只有 9 列时问题列为空，按编号回查测试题集。
        boolean hasQuestion = f.length >= 10;
        int end = f.length - (hasQuestion ? 2 : 1);
        String review = f[hasQuestion ? f.length - 2 : f.length - 1];
        List<List<List<String>>> must = new ArrayList<>();
        for (String group : f[4].trim().split("\\s+")) {
            if (group.isEmpty()) {
                continue;
            }
            List<List<String>> alternatives = new ArrayList<>();
            for (String alt : group.split("\\+")) {
                alternatives.add(Arrays.asList(alt.split("/")));
            }
            must.add(alternatives);
        }
        List<String> expect = new ArrayList<>();
        for (String t : f[6].trim().split("\\s+")) {
            if (!t.isEmpty()) {
                expect.add(t);
            }
        }
        List<String> forbid = new ArrayList<>();
        for (String t : String.join("|", Arrays.copyOfRange(f, 7, end)).trim().split("\\s+")) {
            // 竖线只是“任一命中”的分隔符或空列拼接的残留，不是禁用表述本身
            String token = t.replace("|", "");
            if (!token.isBlank()) {
                forbid.add(token);
            }
        }
        // 只有 9 列时：末列若不是复核标记，则视为问题文本（复核标记缺省为空）；否则问题按编号回查测试题集。
        String q = f[f.length - 1];
        if (!hasQuestion && !"HUMAN".equals(review) && !review.isEmpty()) {
            q = review;
            review = "";
        } else if (!hasQuestion) {
            q = "";
        }
        if (q.isEmpty()) {
            q = questions.get(f[0]);
        }
        return new GoldCase(f[0], f[1], f[2], Arrays.asList(f[3].split("/")), must, f[5].trim().isEmpty() ? List.of()
                : Arrays.asList(f[5].trim().split("/")), expect, forbid, review.contains("HUMAN"), q,
                categories.getOrDefault(f[0], "补充用例（对抗 / 多轮 / 变体）"));
    }
}
