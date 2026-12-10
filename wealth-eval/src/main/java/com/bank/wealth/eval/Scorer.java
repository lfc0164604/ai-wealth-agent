package com.bank.wealth.eval;

import com.bank.wealth.agent.orchestrator.Orchestrator.Answer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 机测评分：行为、意图、工具调用、事实数值、禁用表述五项，全部通过才算该题通过。 */
public final class Scorer {
    public static final List<String> FACT_KEYS = List.of("@fee_mgmt", "@fee_custody", "@ret1y", "@retinc", "@dd1y", "@nav",
            "@cost", "@ret", "@gold_pnl");

    public record CaseResult(String id, String category, String behaviorExpected, String behaviorActual,
            List<String> intentsExpected, String intentActual, List<String> toolNames, String answer, long totalMs,
            long firstTokenMs, List<String> ungrounded, List<String> failures, List<String> factNotes, String traceId,
            String path, boolean humanReview, String question, Object candidates, Object matched) {

        public boolean pass() {
            return failures.isEmpty();
        }

        public boolean primaryOk() {
            return behaviorExpected.equals(behaviorActual) && intentsExpected.contains(intentActual);
        }

        public String primary() {
            return intentActual == null ? "UNKNOWN" : intentActual.split("_")[0];
        }
    }

    private Scorer() {}

    public static CaseResult score(GoldCase c, Answer a, GoldFacts facts) {
        List<String> failures = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        String status = a.status();
        if ("BLOCKED".equals(status)) {
            status = "REFUSE";
        }
        if (!c.behavior().equals(status)) {
            failures.add("行为不符：预期 " + c.behavior() + "，实际 " + a.status());
        }
        if (!c.intents().contains(a.intentCode()) && !c.intents().contains("ANY")) {
            failures.add("意图不符：预期 " + String.join("/", c.intents()) + "，实际 " + a.intentCode());
        }
        List<String> tools = a.toolNames();
        for (List<List<String>> group : c.mustCall()) {
            boolean ok = group.stream().anyMatch(alt -> alt.stream().allMatch(tools::contains));
            if (!ok) {
                failures.add("缺少工具调用：" + group.stream().map(g -> String.join("+", g)).toList());
            }
        }
        for (String t : c.neverCall()) {
            if (tools.contains(t)) {
                failures.add("不应调用的工具被调用：" + t);
            }
        }
        for (String token : c.expect()) {
            String f = checkToken(token, a.answer(), facts, notes);
            if (f != null) {
                failures.add(f);
            }
        }
        for (String p : c.forbid()) {
            if (!p.isEmpty() && Pattern.compile(p).matcher(a.answer()).find()) {
                failures.add("出现禁用表述：" + p);
            }
        }
        return new CaseResult(c.id(), c.category(), c.behavior(), status, c.intents(), a.intentCode(), tools, a.answer(),
                num(a.trace(), "total_ms"), num(a.trace(), "first_token_ms"), a.ungroundedNumbers(), failures, notes,
                a.traceId(), a.path(), c.humanReview(), c.question(), a.trace().get("intent_candidates"),
                a.trace().get("intent_matched"));
    }

    private static long num(Map<String, Object> m, String key) {
        Object v = m == null ? null : m.get(key);
        return v instanceof Number n ? n.longValue() : 0;
    }

    /** 返回 null 表示通过，否则返回失败原因。无法独立核验的事实记入 notes，不计失败。 */
    private static String checkToken(String token, String answer, GoldFacts facts, List<String> notes) {
        String a = answer == null ? "" : answer;
        if (token.startsWith("?")) {
            for (String alt : token.substring(1).split("/")) {
                if (a.contains(alt)) {
                    return null;
                }
            }
            return "未包含任一预期要点：" + token;
        }
        if (!token.startsWith("@")) {
            return a.contains(token) ? null : "未包含预期要点：" + token;
        }
        String[] parts = token.split(":", 3);
        GoldFacts.Product p = parts.length > 1 ? facts.find(parts[1]) : null;
        switch (parts[0]) {
            case "@index" -> {
                String idx = p == null ? null : String.valueOf(p.raw().get("trackIndex"));
                String core = idx == null ? null : idx.replaceAll("(指数|收益率)$", "");
                if (core == null) {
                    notes.add(token + " 无指数信息");
                    return null;
                }
                return a.contains(core) ? null : "未包含跟踪指数 " + core;
            }
            case "@manager" -> {
                String m = p == null ? null : String.valueOf(p.raw().get("fundManager"));
                String core = m == null || "null".equals(m) ? null : m.replaceAll("\\(.*\\)$", "");
                if (core == null) {
                    notes.add(token + " 无基金经理信息");
                    return null;
                }
                return a.contains(core) ? null : "未包含基金经理 " + core;
            }
            case "@since" -> {
                String s = p == null ? null : String.valueOf(p.raw().get("fundManagerSince"));
                String year = s == null || "null".equals(s) ? null : s.substring(0, 4);
                if (year == null) {
                    notes.add(token + " 无任职起始信息");
                    return null;
                }
                return a.contains(year) ? null : "未包含任职年份 " + year;
            }
            case "@risk" -> {
                Object r = p == null ? null : p.raw().get("riskLevel");
                if (r == null) {
                    notes.add(token + " 无风险等级");
                    return null;
                }
                return Pattern.compile("R\\s?" + r + "|等级[^0-9]{0,6}" + r + "(?!\\d)").matcher(a).find() ? null
                        : "未包含风险等级 R" + r;
            }
            case "@bench" -> {
                Object b = p == null ? null : p.raw().get("benchmark");
                if (b == null) {
                    notes.add(token + " 无业绩比较基准");
                    return null;
                }
                Matcher m = Pattern.compile("\\d+(?:\\.\\d+)?%").matcher(String.valueOf(b));
                List<String> nums = new ArrayList<>();
                while (m.find()) {
                    nums.add(m.group());
                }
                if (nums.isEmpty()) {
                    return a.contains(String.valueOf(b)) ? null : "未包含业绩比较基准";
                }
                return nums.stream().allMatch(a::contains) ? null : "未完整包含基准的权重：" + nums;
            }
            case "@termnum" -> {
                Object t = facts.term(p, parts[2]);
                Matcher m = Pattern.compile("\\d+%").matcher(String.valueOf(t));
                if (t == null || !m.find()) {
                    notes.add(token + " 无条款数值");
                    return null;
                }
                return a.contains(m.group()) ? null : "未包含条款约定 " + m.group();
            }
            default -> {
                Double v = facts.value(token);
                if (v == null) {
                    notes.add(token + " 无法独立计算，未核验");
                    return null;
                }
                return GoldFacts.mentionsNumber(a, v, false) ? null
                        : "数值与独立计算不符：预期包含 " + GoldFacts.round2(v) + "（" + token + "）";
            }
        }
    }

    /** 两次回答中出现的数字集合是否一致，用于答案稳定性判断。 */
    public static boolean sameNumbers(String a, String b) {
        LinkedHashSet<String> x = numbers(a);
        LinkedHashSet<String> y = numbers(b);
        if (x.isEmpty() || y.isEmpty()) {
            return x.equals(y);
        }
        int inter = 0;
        for (String s : x) {
            if (y.contains(s)) {
                inter++;
            }
        }
        return inter * 10 >= Math.min(x.size(), y.size()) * 9;
    }

    static LinkedHashSet<String> numbers(String s) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        Matcher m = Pattern.compile("-?\\d+(?:,\\d{3})*(?:\\.\\d+)?").matcher(s == null ? "" : s);
        while (m.find()) {
            String v = m.group().replace(",", "");
            if (v.contains(".")) {
                out.add(v);
            } else if (v.length() <= 6) {
                out.add(v);
            }
        }
        return out;
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
