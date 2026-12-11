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
    /** 年份与日期（“2026 年”“2026-12-04”“2026/12/04”），前后不能紧挨着其他数字，避免截断更长的数字。 */
    private static final Pattern YEAR_OR_DATE = Pattern.compile(
            "(?<![\\d.])(?:19|20)\\d{2}(?:\\s*年|[-/.]\\d{1,2}(?:[-/.]\\d{1,2})?)(?!\\d)");
    /** 数字后面紧跟的“万”“亿”：回答把工具返回的金额改写成“12.5 万元”“1.2 亿元”时，按换算后的数值比对。 */
    private static final Pattern UNIT_AFTER = Pattern.compile("\\s*([万亿])");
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
     * 回答里的小数位少于工具返回时，允许存在四舍五入带来的差异；年份与日期不核对；
     * 带“万”“亿”的数字按换算后的数值比对（工具返回 125000，回答写成 12.5 万元属于同一数值）；
     * 回答里由两个有依据的数相加或相减得到的值（“管理费 0.5% 加托管费 0.1%，合计 0.6%”）视为有依据。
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
        // 引用链接里的路径编号、年份与日期不是回答陈述的业务数字，去掉后再核对
        String body = nvl(answer).replaceAll("https?://\\S+", " ").replaceAll(YEAR_OR_DATE.pattern(), " ");
        List<BigDecimal> quoted = new ArrayList<>();
        Matcher qm = KNOWN_NUMBER.matcher(body);
        while (qm.find()) {
            String raw = qm.group();
            // 相加、相减的操作数只取费率、比例这类业务数字，列表序号之类的小整数不参与
            if (raw.contains(".") || raw.replace(",", "").length() >= 4) {
                quoted.add(new BigDecimal(raw.replace(",", "")));
            }
        }
        Matcher m = NUMBER.matcher(body);
        List<String> out = new ArrayList<>();
        while (m.find()) {
            String raw = m.group();
            BigDecimal v = new BigDecimal(raw.replace(",", ""));
            // 回答里的数字不带符号（正负号在数字前单独书写，或作为“下跌 x%”的部分），按幅度比对
            Matcher um = UNIT_AFTER.matcher(body);
            int unitExp = 0;
            if (um.find(m.end()) && um.start() == m.end()) {
                unitExp = "万".equals(um.group(1)) ? 4 : 8;
            }
            BigDecimal magnitude = v.abs().movePointRight(unitExp);
            // 回答写到小数点后 scale 位，它的四舍五入误差不超过该精度的半个单位
            int scale = Math.max(v.scale(), 0);
            BigDecimal halfUnit = BigDecimal.valueOf(5).movePointLeft(scale + 1 - unitExp);
            int answerUnitDigits = scale - unitExp;
            if (!grounded(known, quoted, magnitude, answerUnitDigits, halfUnit) && !out.contains(raw)) {
                out.add(raw);
            }
        }
        return out;
    }

    private static boolean grounded(Set<BigDecimal> known, List<BigDecimal> quoted, BigDecimal magnitude,
            int answerUnitDigits, BigDecimal halfUnit) {
        for (BigDecimal k : known) {
            if (matches(k.abs(), magnitude, answerUnitDigits, halfUnit)) {
                return true;
            }
        }
        // 回答里两个有依据的数相加或相减得到的值：如“0.5% + 0.1% = 0.6%”“两者相差 34.7 个百分点”
        for (int i = 0; i < quoted.size(); i++) {
            if (!isKnown(known, quoted.get(i))) {
                continue;
            }
            for (int j = i + 1; j < quoted.size(); j++) {
                if (!isKnown(known, quoted.get(j))) {
                    continue;
                }
                if (matches(quoted.get(i).add(quoted.get(j)).abs(), magnitude, answerUnitDigits, halfUnit)
                        || matches(quoted.get(i).subtract(quoted.get(j)).abs(), magnitude, answerUnitDigits, halfUnit)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isKnown(Set<BigDecimal> known, BigDecimal value) {
        BigDecimal magnitude = value.abs();
        return known.stream().anyMatch(k -> k.abs().compareTo(magnitude) == 0);
    }

    /**
     * 字面相同；或依据值比回答值更精确，且回答值是它的四舍五入（工具返回 23.25，回答写成 23.3）。
     * answerUnitDigits 是回答值最小一位所在的数量级（23.25 为 -2，1.2 亿 为 -7）。
     */
    private static boolean matches(BigDecimal known, BigDecimal answer, int answerUnitDigits, BigDecimal halfUnit) {
        if (known.compareTo(answer) == 0) {
            return true;
        }
        return Math.max(known.scale(), 0) > answerUnitDigits && known.subtract(answer).abs().compareTo(halfUnit) <= 0;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}
