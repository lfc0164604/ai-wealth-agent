package com.bank.wealth.agent.intent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 产品名称词表：意图识别时判断问题里是否提到了具体产品。
 * 词表是产品主数据的只读本地缓存（启动时从数据目录加载），生产环境由产品主数据中心下发并定时刷新。
 */
public final class ProductLexicon {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 产品主数据中还有费率、净值等字段，词表只关心代码、名称与别名。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record Entry(String code, String name, List<String> aliases, String manager) {
        public Entry {
            aliases = aliases == null ? List.of() : aliases;
        }

        /**
         * 去掉管理人前缀后的核心名称，如“广发沪深300ETF联接A”得到“沪深300ETF联接A”。
         * 客户常省略管理人直接说核心名称，只在按全称、别名都匹配不到时兜底使用。
         */
        String coreName() {
            if (name == null) {
                return "";
            }
            String n = normalize(name);
            String m = manager == null ? "" : normalize(manager).replaceAll("(基金|理财|证券|资管|保险|人寿|银行)+$", "");
            return !m.isEmpty() && n.startsWith(m) && n.length() - m.length() >= 4 ? n.substring(m.length()) : "";
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public static ProductLexicon empty() {
        return new ProductLexicon(List.of());
    }

    /** 依次加载一个或多个产品主数据文件（人工整理的产品与由持仓推导的产品）。 */
    public static ProductLexicon load(Path... files) {
        List<Entry> list = new ArrayList<>();
        for (Path f : files) {
            if (f == null || !Files.exists(f)) {
                continue;
            }
            try {
                list.addAll(MAPPER.readValue(f.toFile(), new TypeReference<>() {}));
            } catch (IOException e) {
                throw new IllegalStateException("产品词表加载失败: " + f, e);
            }
        }
        return new ProductLexicon(list);
    }

    private ProductLexicon(List<Entry> entries) {
        this.entries.addAll(entries);
    }

    /**
     * 问题中出现的产品条目，按出现位置排序。同一产品的多个别名只保留最长的一个；
     * 一个产品的别名如果只是另一个产品名称的一部分（如“易方达黄金ETF”出现在“易方达黄金ETF联接A”里），
     * 只保留名称更长的那个，避免把一个产品识别成两个产品。
     */
    public List<Entry> findEntries(String text) {
        List<int[]> spans = hitSpans(text);
        List<Entry> out = new ArrayList<>();
        for (int[] s : spans) {
            Entry e = entries.get(s[2]);
            if (out.stream().noneMatch(x -> x.code().equals(e.code()))) {
                out.add(e);
            }
        }
        return out;
    }

    /** 把问题中出现的产品名称替换成占位符，供研究类意图匹配使用（产品名里的行业词不代表行业研究意图）。 */
    public String mask(String text) {
        String t = normalize(text);
        List<int[]> spans = hitSpans(text);
        // 从后往前替换，避免替换后区间位移
        spans.sort((a, b) -> Integer.compare(b[0], a[0]));
        StringBuilder sb = new StringBuilder(t);
        for (int[] s : spans) {
            sb.replace(s[0], s[1], "〇");
        }
        return sb.toString();
    }

    /** 命中区间 [起点, 终点, 条目下标]，已剔除被更长命中覆盖的区间。 */
    private List<int[]> hitSpans(String text) {
        String t = normalize(text);
        List<int[]> out = scan(t, false);
        if (out.isEmpty()) {
            // 全称和别名都没有匹配到时，再按产品代码、省略管理人前缀的核心名称兜底
            out = scan(t, true);
        }
        return out;
    }

    private List<int[]> scan(String t, boolean fallback) {
        List<int[]> cands = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            String hit = "";
            boolean exact = false;
            String n = e.name() == null ? "" : normalize(e.name());
            if (!n.isEmpty() && t.contains(n)) {
                hit = n;
                exact = true;
            }
            for (String a : e.aliases()) {
                String na = a == null ? "" : normalize(a);
                if (!na.isEmpty() && t.contains(na) && na.length() > hit.length()) {
                    hit = na;
                    exact = false;
                }
            }
            if (hit.isEmpty() && fallback) {
                String c = e.coreName();
                if (!c.isEmpty() && t.contains(c)) {
                    hit = c;
                }
                if (hit.isEmpty() && e.code() != null && e.code().length() >= 5
                        && Pattern.compile("(?<!\\d)" + Pattern.quote(e.code()) + "(?!\\d)").matcher(t).find()) {
                    hit = e.code();
                }
            }
            if (!hit.isEmpty()) {
                int start = t.indexOf(hit);
                cands.add(new int[] {start, start + hit.length(), i, exact ? 1 : 0});
            }
        }
        // 起点靠前、名称更长的优先；完全相同的位置上优先保留名称与命中文字一致的产品
        cands.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0])
                : a[1] - a[0] != b[1] - b[0] ? Integer.compare(b[1] - b[0], a[1] - a[0])
                : b[3] != a[3] ? Integer.compare(b[3], a[3]) : Integer.compare(a[2], b[2]));
        List<int[]> out = new ArrayList<>();
        for (int[] c : cands) {
            boolean covered = false;
            for (int[] k : out) {
                if (c[0] >= k[0] && c[1] <= k[1]) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                out.add(c);
            }
        }
        out.sort((a, b) -> Integer.compare(a[0], b[0]));
        return out;
    }

    /** 返回问题中出现的具体产品名称。 */
    public List<String> find(String text) {
        return findEntries(text).stream().map(Entry::name).toList();
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public static String normalize(String s) {
        return s.replaceAll("[\\s\\u3000]", "").replace('（', '(').replace('）', ')').toLowerCase(Locale.ROOT);
    }
}
