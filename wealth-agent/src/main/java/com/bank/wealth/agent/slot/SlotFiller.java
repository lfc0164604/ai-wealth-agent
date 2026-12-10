package com.bank.wealth.agent.slot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 槽位抽取：从问题中识别金额、期限、风险偏好与目标收益，供澄清判断和专家智能体使用。
 * 这里只做确定性的规则抽取；大模型通道下，抽取结果随问题一并交给专家智能体。
 */
public final class SlotFiller {
    private static final Pattern WAN = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*万(?:元|块钱)?");
    private static final Pattern YUAN = Pattern.compile("(\\d{5,})\\s*(?:元|块钱)");
    private static final Pattern YEARS = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*年(?!化|龄|以上|以上?)");
    private static final Pattern YEARS_CN = Pattern.compile("([一二两三四五六七八九十]+)年");
    private static final Pattern MONTHS = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(?:个)?月");
    private static final Pattern DAYS = Pattern.compile("(\\d+)\\s*天");
    private static final Pattern RISK = Pattern.compile("(保守|稳健|平衡|成长|进取)型?|[Rr]([1-5])(?!\\d)|求稳|低风险");
    private static final Pattern LIQUID = Pattern.compile("随时能取|随取随用|活期|活钱|灵活取用|流动性较好");
    private static final Pattern TARGET = Pattern.compile("年化(?:收益)?\\s*(?:达到|约为|为|在)?\\s*(\\d+(?:\\.\\d+)?)\\s*%?\\s*(?:-|~|到|至)\\s*(\\d+(?:\\.\\d+)?)\\s*%"
            + "|年化(?:收益)?\\s*(?:达到|约为|为)?\\s*(\\d+(?:\\.\\d+)?)\\s*%");
    private static final String[] CN_NUM = {"", "一", "二", "两", "三", "四", "五", "六", "七", "八", "九", "十"};

    public record Slots(Double amountWan, Integer horizonMonths, boolean liquidOnly, Integer riskLevel, String riskLabel,
            Double targetLowPct, Double targetHighPct) {

        public Map<String, String> toMap() {
            Map<String, String> m = new LinkedHashMap<>();
            if (amountWan != null) {
                m.put("amount_wan", String.valueOf(amountWan));
            }
            if (horizonMonths != null) {
                m.put("horizon_months", String.valueOf(horizonMonths));
            }
            if (liquidOnly) {
                m.put("liquidity", "flexible");
            }
            if (riskLevel != null) {
                m.put("risk_level", String.valueOf(riskLevel));
                m.put("risk_label", riskLabel);
            }
            if (targetLowPct != null) {
                m.put("target_return_pct", targetLowPct + "-" + targetHighPct);
            }
            return m;
        }
    }

    public Slots extract(String text) {
        String t = text == null ? "" : text;
        Double amount = first(WAN, t, v -> Double.parseDouble(v));
        if (amount == null) {
            Double yuan = first(YUAN, t, v -> Double.parseDouble(v));
            amount = yuan == null ? null : Math.round(yuan / 1000) / 10.0;
        }
        Integer horizon = first(YEARS, t, v -> (int) Math.round(Double.parseDouble(v) * 12));
        if (horizon == null) {
            horizon = first(YEARS_CN, t, v -> cnNumber(v) * 12);
        }
        if (horizon == null) {
            horizon = first(MONTHS, t, v -> (int) Math.round(Double.parseDouble(v)));
        }
        if (horizon == null && Pattern.compile("半年来|半年内|半年期|六个月|6个月").matcher(t).find()) {
            horizon = 6;
        }
        if (horizon == null) {
            Integer days = first(DAYS, t, Integer::parseInt);
            horizon = days == null ? null : Math.max(1, days / 30);
        }
        boolean liquid = LIQUID.matcher(t).find();
        if (liquid && horizon == null) {
            horizon = 0;
        }
        Matcher rm = RISK.matcher(t);
        Integer risk = null;
        String riskLabel = null;
        while (rm.find() && risk == null) {
            if (rm.group(2) != null) {
                risk = Integer.parseInt(rm.group(2));
            } else if ("求稳".equals(rm.group()) || "低风险".equals(rm.group())) {
                risk = 2;
            } else {
                risk = "保守".equals(rm.group(1)) ? 1 : "稳健".equals(rm.group(1)) ? 2 : "平衡".equals(rm.group(1)) ? 3
                        : "成长".equals(rm.group(1)) ? 4 : 5;
            }
            riskLabel = List.of("", "保守型", "稳健型", "平衡型", "成长型", "进取型").get(risk);
        }
        Double low = null;
        Double high = null;
        Matcher tm = TARGET.matcher(t);
        if (tm.find()) {
            if (tm.group(1) != null) {
                low = Double.parseDouble(tm.group(1));
                high = Double.parseDouble(tm.group(2));
            } else {
                low = Double.parseDouble(tm.group(3));
                high = low;
            }
        }
        return new Slots(amount, horizon, liquid, risk, riskLabel, low, high);
    }

    private static <T> T first(Pattern p, String text, java.util.function.Function<String, T> convert) {
        Matcher m = p.matcher(text);
        if (m.find()) {
            try {
                return convert.apply(m.group(1));
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    private static int cnNumber(String s) {
        int idx = List.of(CN_NUM).indexOf(s);
        return idx > 0 ? idx : 1;
    }

    /** 把数字转成中文量级的可读写法，用于澄清话术与基线回答。 */
    public static String amountText(double wan) {
        if (wan >= 10000) {
            return String.format(Locale.ROOT, "%.2f 亿", wan / 10000);
        }
        return String.format(Locale.ROOT, wan == Math.floor(wan) ? "%.0f 万" : "%.2f 万", wan);
    }

    /** 期限的中文写法。0 表示活期或随时可取。 */
    public static String horizonText(Integer months) {
        if (months == null) {
            return "未说明";
        }
        if (months == 0) {
            return "随时可取";
        }
        if (months % 12 == 0) {
            return (months / 12) + " 年";
        }
        return months + " 个月";
    }

    public static List<String> missing(Slots s) {
        List<String> out = new ArrayList<>();
        if (s.amountWan() == null) {
            out.add("missing_amount");
        }
        if (s.horizonMonths() == null) {
            out.add("missing_horizon");
        }
        if (s.riskLevel() == null) {
            out.add("missing_risk");
        }
        return out;
    }
}
