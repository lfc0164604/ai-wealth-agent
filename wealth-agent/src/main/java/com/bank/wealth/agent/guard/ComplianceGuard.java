package com.bank.wealth.agent.guard;

import com.bank.wealth.agent.intent.IntentRouter.RouteDecision;
import com.bank.wealth.agent.rule.RuleConfig.CompiledCompliance;
import com.bank.wealth.agent.rule.RuleConfig.InputRule;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 合规护栏。输入侧在调用模型前拦截红线问题，输出侧在模型回答后复核：
 * 命中禁用表述的句子被替换，出现买卖结论时追加免责声明，并统计无数据依据的数字。
 */
public final class ComplianceGuard {
    /** 带小数点或至少四位数的数字才做依据校验，避免把 R2、2026 这类写法算进来。 */
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*\\.\\d+|\\d{4,}");
    private static final Pattern DATE_LIKE = Pattern.compile("\\d{4}[-/.年]\\d{1,2}");
    /** 工具返回与问题中的数字：带正负号、千分位或小数；大数在工具返回里可能以科学计数法序列化。 */
    private static final Pattern KNOWN_NUMBER = Pattern.compile("-?\\d[\\d,]*(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");

    public record Decision(String action, String code, String text) {
        public boolean blocked() {
            return !"PASS".equals(action);
        }
    }

    public record OutputDecision(boolean blocked, String code, String text) {}

    private final CompiledCompliance rules;

    public ComplianceGuard(CompiledCompliance rules) {
        this.rules = rules;
    }

    public Decision checkInput(String question, RouteDecision route) {
        if (route.code() != null && route.code().startsWith("RED_LINE_")) {
            for (InputRule r : rules.inputRules()) {
                if (r.code().equals(route.code()) && "REFUSE".equals(r.action())) {
                    return new Decision("REFUSE", r.code(), r.responses().get(0));
                }
            }
        }
        if ("OUT_OF_SCOPE".equals(route.code())) {
            return new Decision("OUT_OF_SCOPE", route.code(), rules.outOfScopeResponses().get(0));
        }
        if ("GREETING".equals(route.code())) {
            return new Decision("GREETING", route.code(), rules.greetingResponses().get(0));
        }
        return new Decision("PASS", null, null);
    }

    /**
     * 输出复核按句处理：命中禁用表述的句子被替换为合规提示，其余内容保留；
     * 只有整段回答都被替换时才判定为拦截。这样可以避免“任何产品都无法承诺收益”这类合规说明
     * 让整段客观陈述一起被丢弃。
     */
    public OutputDecision checkOutput(String answer) {
        String[] sentences = nvl(answer).split("(?<=。)|(?<=！)|(?<=\\n)");
        StringBuilder kept = new StringBuilder();
        int total = 0;
        int replaced = 0;
        String code = null;
        for (String sentence : sentences) {
            if (sentence.isBlank()) {
                continue;
            }
            total++;
            String hitCode = null;
            String replacement = null;
            for (int i = 0; i < rules.outputRules().size(); i++) {
                if (rules.outputPatterns().get(i).matcher(sentence).find()) {
                    hitCode = rules.outputRules().get(i).code();
                    replacement = rules.outputRules().get(i).replacement();
                    break;
                }
            }
            if (hitCode == null) {
                kept.append(sentence);
            } else {
                replaced++;
                code = code == null ? hitCode : code + "," + hitCode;
                kept.append(replacement);
            }
        }
        if (total == 0) {
            return new OutputDecision(false, null, answer);
        }
        // 合规提示本身可能命中同一规则（如“收益承诺”字样），重复执行会误伤，只处理一遍
        return new OutputDecision(replaced == total, code, kept.toString());
    }

    /** 回答出现买入卖出等结论性表述时，返回需要追加的提示；否则返回 null。 */
    public String conclusionNotice(String answer) {
        for (Pattern p : rules.conclusionPatterns()) {
            if (p.matcher(answer).find()) {
                return rules.noConclusionNotice();
            }
        }
        return null;
    }

    /**
     * 回答中出现、但问题与工具返回里都找不到的数字。仅作为疑似编造的提示，交由评测与人工复核判断。
     * 数值按大小比对而不是按字面比对：工具返回 0.5，回答写成 0.50% 属于同一数值；
     * 回答里的小数位少于工具返回时，允许存在四舍五入带来的差异。
     */
    public List<String> ungroundedNumbers(String answer, String question, String evidence) {
        return ungroundedNumbers(answer, question, evidence, List.of());
    }

    /**
     * derived 是回答过程中登记过计算式的派生值（如“8 只产品近一年收益的平均值”）。
     * 它们不是工具直接返回的，但有计算留痕可追溯，同样视为有依据。
     */
    public List<String> ungroundedNumbers(String answer, String question, String evidence, Collection<BigDecimal> derived) {
        Set<BigDecimal> known = new HashSet<>();
        Matcher km = KNOWN_NUMBER.matcher(nvl(question) + "\n" + nvl(evidence));
        while (km.find()) {
            known.add(new BigDecimal(km.group().replace(",", "")));
        }
        if (derived != null) {
            known.addAll(derived);
        }
        // 引用链接里的路径编号不是回答陈述的业务数字，不参与依据校验
        String body = nvl(answer).replaceAll("https?://\\S+", " ");
        Matcher m = NUMBER.matcher(body);
        List<String> out = new ArrayList<>();
        while (m.find()) {
            String raw = m.group();
            // 四位整数若是年份或日期的一部分，不作为需要核对的业务数字
            if (raw.matches("(19|20)\\d{2}")) {
                String tail = body.substring(m.end(), Math.min(body.length(), m.end() + 1));
                if (DATE_LIKE.matcher(raw + tail).find()) {
                    continue;
                }
            }
            BigDecimal v = new BigDecimal(raw.replace(",", ""));
            int scale = Math.max(v.scale(), 0);
            BigDecimal halfUnit = BigDecimal.ONE.movePointLeft(scale + 1).multiply(BigDecimal.valueOf(5));
            // 回答里的数字不带符号（正负号在数字前单独书写，或作为“下跌 x%”的一部分），按幅度比对
            BigDecimal magnitude = v.abs();
            boolean grounded = known.stream().anyMatch(k -> {
                BigDecimal a = k.abs();
                int c = a.compareTo(magnitude);
                // 字面相同；或工具值精度更高，回答值是它的四舍五入
                return c == 0 || (Math.max(a.scale(), 0) > scale && a.subtract(magnitude).abs().compareTo(halfUnit) <= 0);
            });
            if (!grounded && !out.contains(raw)) {
                out.add(raw);
            }
        }
        return out;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
