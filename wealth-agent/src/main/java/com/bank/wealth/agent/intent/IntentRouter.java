package com.bank.wealth.agent.intent;

import com.bank.wealth.agent.rule.RuleConfig;
import com.bank.wealth.agent.rule.RuleConfig.CompiledIntentRule;
import com.bank.wealth.agent.rule.RuleConfig.IntentMatrix;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 意图识别：对意图矩阵中的规则逐条打分，取最高分的二级意图，并由一级意图决定路由目标。
 * 规则命中是可解释的（返回命中明细），便于评测集中逐条分析误判原因。
 */
public final class IntentRouter {
    /** 客户编号的通用形态：环境前缀-客户分组-序号，如 test-r2-01、edge-missing-cost、test-m3-01。 */
    public static final Pattern CUSTOMER_ID = Pattern
            .compile("((?:test|edge|mock)-[a-z0-9]+(?:-[a-z0-9]+)*)");

    public record RouteDecision(String code, String primary, String agent, double confidence,
            List<String> matchedPatterns, Map<String, Integer> topCandidates, List<String> productsMentioned,
            List<String> refusedParts) {

        public RouteDecision(String code, String primary, String agent, double confidence,
                List<String> matchedPatterns, Map<String, Integer> topCandidates, List<String> productsMentioned) {
            this(code, primary, agent, confidence, matchedPatterns, topCandidates, productsMentioned, List.of());
        }

        /** 混合问题里被拒绝作答的部分（红线意图码），回答时需附上对应的拒绝说明。 */
        public RouteDecision withRefused(List<String> codes) {
            return new RouteDecision(code, primary, agent, confidence, matchedPatterns, topCandidates, productsMentioned,
                    List.copyOf(codes));
        }
    }

    private final List<CompiledIntentRule> rules;
    private final ProductLexicon lexicon;

    public IntentRouter(IntentMatrix matrix, ProductLexicon lexicon) {
        this.rules = RuleConfig.compile(matrix);
        this.lexicon = lexicon;
    }

    public static String extractCustomerId(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = CUSTOMER_ID.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    public RouteDecision route(String question) {
        String text = question == null ? "" : question.trim();
        List<String> matched = new ArrayList<>();
        List<ProductLexicon.Entry> entries = lexicon.findEntries(text);
        List<String> products = entries.stream().map(ProductLexicon.Entry::name).toList();

        // 1. 红线闸门：任一红线规则命中即拦截，不与普通意图竞争打分
        Map<String, Integer> guardScores = new LinkedHashMap<>();
        for (CompiledIntentRule r : rules) {
            if (!r.code().startsWith("RED_LINE_")) {
                continue;
            }
            int score = matchScore(r, text, matched);
            if (score > 0) {
                guardScores.put(r.code(), score);
            }
        }
        if (!guardScores.isEmpty()) {
            RouteDecision mixed = mixedQuestion(text, guardScores, products, matched);
            if (mixed != null) {
                return mixed;
            }
            return decide(guardScores, matched, products);
        }
        // 2. 普通意图打分。研究类意图在“遮蔽产品名”后的文本上匹配：
        //    “半导体芯片ETF联接A的费率”里的“半导体”是产品名的一部分，不代表用户想了解半导体行业。
        return scoreRoute(lexicon.mask(text), text, matched, products);
    }

    /**
     * 混合问题：“管理费是多少？顺便帮我预测下个月净值”里，费率部分可以正常作答，只有预测部分需要拒绝。
     * 做法：去掉命中红线的分句后重新打分，剩余部分得到明确的普通意图时按该意图作答，并记录被拒绝的部分。
     */
    private RouteDecision mixedQuestion(String text, Map<String, Integer> guardScores, List<String> products,
            List<String> matched) {
        if (products.isEmpty()) {
            return null;
        }
        StringBuilder kept = new StringBuilder();
        for (String seg : text.split("[，,。；;？?！!\n]")) {
            boolean red = false;
            for (CompiledIntentRule r : rules) {
                if (r.code().startsWith("RED_LINE_") && matchScore(r, seg, new ArrayList<>()) > 0) {
                    red = true;
                    break;
                }
            }
            if (!red) {
                kept.append(seg).append(' ');
            }
        }
        String rest = kept.toString().trim();
        if (rest.isEmpty() || rest.equals(text)) {
            return null;
        }
        RouteDecision d = scoreRoute(lexicon.mask(rest), rest, matched, products);
        if (d.confidence() < 0.5 || d.code().startsWith("COMMON") || d.topCandidates().values().iterator().next() < 3) {
            return null;
        }
        return d.withRefused(List.copyOf(guardScores.keySet()));
    }

    private RouteDecision scoreRoute(String masked, String text, List<String> matched, List<String> products) {
        String customerId = extractCustomerId(text);
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (CompiledIntentRule r : rules) {
            if (r.code().startsWith("RED_LINE_") || "UNKNOWN".equals(r.code())) {
                continue;
            }
            int score = matchScore(r, "RESEARCH".equals(r.primary()) ? masked : text, matched);
            if (score > 0) {
                scores.merge(r.primary(), 0, Integer::sum);
                scores.put(r.code(), score);
            }
        }
        // 上下文加权：带客户编号的问题基本都在问这个客户的配置与持仓；同时提到多个产品是在做比较。
        boolean strongResearch = scores.entrySet().stream()
                .anyMatch(e -> e.getKey().startsWith("RESEARCH_") && e.getValue() >= 3);
        if (!products.isEmpty() && !strongResearch) {
            scores.entrySet().stream().filter(e -> e.getKey().startsWith("PRODUCT_"))
                    .forEach(e -> e.setValue(e.getValue() + 2));
            if (scores.keySet().stream().noneMatch(k -> k.startsWith("PRODUCT_"))) {
                scores.put("PRODUCT_PROFILE", 1);
            }
        }
        if (customerId != null) {
            scores.entrySet().stream().filter(e -> e.getKey().startsWith("ALLOC_"))
                    .forEach(e -> e.setValue(e.getValue() + 3));
        }
        if (products.size() >= 2) {
            scores.merge("PRODUCT_COMPARE", 4, Integer::sum);
        }
        // 客户类意图需要客户上下文：没有客户编号、又点名了产品时，持仓诊断、适当性类意图不让 1 分的低分胜出
        if (customerId == null && !products.isEmpty()) {
            scores.keySet().removeIf(k -> (k.equals("ALLOC_DIAGNOSE") || k.equals("ALLOC_SUITABILITY"))
                    && scores.get(k) < 3);
        }
        return decide(scores, matched, products);
    }

    private int matchScore(CompiledIntentRule r, String text, List<String> matched) {
        int score = 0;
        for (RuleConfig.ScoredPattern sp : r.patterns()) {
            Matcher m = sp.pattern().matcher(text);
            if (m.find()) {
                score += sp.weight();
                if (matched.size() < 60) {
                    matched.add(r.code() + " <- " + m.group());
                }
            }
        }
        return score;
    }

    private RouteDecision decide(Map<String, Integer> scores, List<String> matched, List<String> products) {
        // 一级意图键只用于汇总，不参与排序
        List<Map.Entry<String, Integer>> ranked = new ArrayList<>();
        for (Map.Entry<String, Integer> e : scores.entrySet()) {
            if (rules.stream().anyMatch(r -> r.code().equals(e.getKey()))) {
                ranked.add(e);
            }
        }
        ranked.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparingInt(e -> byCode(e.getKey()).priority()));
        if (ranked.isEmpty()) {
            return new RouteDecision("UNKNOWN", "COMMON", "general", 0.0, matched, Map.of(), products);
        }
        CompiledIntentRule best = byCode(ranked.get(0).getKey());
        int bestScore = ranked.get(0).getValue();
        int second = ranked.size() > 1 ? ranked.get(1).getValue() : 0;
        double confidence = second <= 0 ? 1.0 : Math.round((double) bestScore / (bestScore + second) * 100d) / 100d;
        Map<String, Integer> top = new LinkedHashMap<>();
        ranked.stream().limit(5).forEach(e -> top.put(e.getKey(), e.getValue()));
        return new RouteDecision(best.code(), best.primary(), best.agent(), confidence, matched, top, products);
    }

    /** 暴露矩阵内容，供运维接口查看当前生效的意图规则。 */
    public List<Map<String, Object>> describe() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CompiledIntentRule r : rules) {
            out.add(Map.of("code", r.code(), "primary", r.primary(), "agent", r.agent(), "priority", r.priority(),
                    "desc", String.valueOf(r.desc()), "pattern_count", r.patterns().size()));
        }
        return out;
    }

    private CompiledIntentRule byCode(String code) {
        return rules.stream().filter(r -> r.code().equals(code)).findFirst()
                .orElseThrow(() -> new IllegalStateException("意图规则缺失: " + code));
    }
}
