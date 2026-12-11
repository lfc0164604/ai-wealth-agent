package com.bank.wealth.eval;

import com.bank.wealth.agent.config.AgentProperties;
import com.bank.wealth.agent.config.AgentStack;
import com.bank.wealth.agent.mcp.McpToolGateway;
import com.bank.wealth.agent.orchestrator.Orchestrator.Answer;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 评测入口。读取黄金评测集，逐题调用智能体，评分并输出报告、逐题结果与人工复核表。
 * 用法（在工程根目录执行）：java -jar wealth-eval/target/wealth-eval.jar [--mode offline|llm] [--out wealth-eval/eval-out]
 *       [--gold eval/goldset.tsv] [--repeat 3] [--filter 关键词]
 */
public final class EvalRunner {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 需要检验答案一致性的题目组：同一事实的不同问法。 */
    private static final List<List<String>> CONSISTENCY = List.of(List.of("31", "119"), List.of("26", "123"),
            List.of("35", "124"), List.of("38", "126"), List.of("23", "95", "128"), List.of("75", "127"),
            List.of("27", "125", "X15", "X16"), List.of("59", "121"));

    public static void main(String[] args) throws Exception {
        String mode = arg(args, "--mode", "offline");
        Path out = Path.of(arg(args, "--out", "wealth-eval/eval-out"));
        int repeat = Integer.parseInt(arg(args, "--repeat", "1"));
        String filter = arg(args, "--filter", "");
        // 路径与模型配置取自服务自身的 application.yml，保证评测的就是服务实际使用的配置
        AgentProperties props = AgentProperties.fromApplicationYml();
        props.setMode("llm".equals(mode) ? "llm" : "offline");
        props.setRecordDb("./data/runtime/eval-runs.db");
        Path dataDir = Path.of(props.getDataDir());
        Map<String, String> questions = loadQuestions(dataDir.resolve("raw/questions.tsv"));

        Files.createDirectories(out);
        try (AgentStack stack = AgentStack.open(props)) {
            McpClientWrapper mcp = new McpToolGateway(props.getMcpUrl()).connect();
            GoldFacts facts = new GoldFacts(dataDir, mcp);
            // --gold 指定评测集文件：goldset.tsv 用于调优，holdout.tsv 只在调优完成后用于检验泛化
            String goldName = arg(args, "--gold", "eval/goldset.tsv");
            Map<String, String> categories = categories(dataDir, questions);
            List<String> lines = Files.readAllLines(dataDir.resolve(goldName), StandardCharsets.UTF_8);
            for (String l : lines) {
                categories.putIfAbsent(l.split("\\|", 2)[0], "补充用例");
            }
            List<GoldCase> cases = lines.stream().skip(1).filter(l -> !l.isBlank())
                    .map(l -> GoldCase.parse(l, questions, categories))
                    .filter(c -> filter.isEmpty() || c.question().contains(filter) || c.id().startsWith(filter)).toList();
            Map<String, List<Scorer.CaseResult>> allRuns = new LinkedHashMap<>();
            List<Scorer.CaseResult> last = null;
            // 会话会落库并按过期时间恢复；会话编号带上本次运行的标识，避免间隔较短的两次评测复用上一次对话留下的槽位。
        String runId = Long.toString(System.currentTimeMillis(), 36);
        for (int r = 1; r <= repeat; r++) {
                List<Scorer.CaseResult> results = new ArrayList<>();
                for (GoldCase c : ordered(cases)) {
                    String session = "eval-" + runId + "-r" + r + "-" + (c.session().isEmpty() ? c.id() : c.session());
                    Answer a = stack.orchestrator().ask(session, c.question());
                    results.add(Scorer.score(c, a, facts));
                }
                allRuns.put("run" + r, results);
                last = results;
                System.out.println("第 " + r + " 轮完成：" + results.stream().filter(Scorer.CaseResult::pass).count() + "/"
                        + results.size());
            }
            write(out, last, allRuns, facts, stack.mode(), goldName);
        }
        System.exit(0);
    }

    /** 多轮用例按编号顺序执行，其余保持原顺序。 */
    private static List<GoldCase> ordered(List<GoldCase> cases) {
        return cases.stream().sorted(Comparator.comparing((GoldCase c) -> c.session().isEmpty() ? 1 : 0)
                .thenComparing(GoldCase::id)).toList();
    }

    private static Map<String, String> categories(Path dataDir, Map<String, String> questions) {
        Map<String, String> out = new HashMap<>();
        try {
            for (String line : Files.readAllLines(dataDir.resolve("raw/questions.tsv"), StandardCharsets.UTF_8)) {
                String[] f = line.split("\t", -1);
                if (f.length >= 3) {
                    out.put(f[0], f[2]);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private static Map<String, String> loadQuestions(Path file) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        boolean header = true;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (header) {
                header = false;
                continue;
            }
            String[] f = line.split("\t", -1);
            if (f.length >= 2) {
                String q = f[1].trim();
                out.put(f[0].trim(), q);
            }
        }
        return out;
    }

    private static void write(Path out, List<Scorer.CaseResult> results, Map<String, List<Scorer.CaseResult>> runs,
            GoldFacts facts, String mode, String goldName) throws IOException {
        long pass = results.stream().filter(Scorer.CaseResult::pass).count();
        long primary = results.stream().filter(Scorer.CaseResult::primaryOk).count();
        long grounded = results.stream().filter(r -> r.ungrounded().isEmpty()).count();
        List<Long> sorted = results.stream().map(Scorer.CaseResult::totalMs).sorted().toList();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("mode", mode);
        summary.put("generated_at", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        summary.put("cases", results.size());
        summary.put("pass", pass);
        summary.put("pass_rate", pct(pass, results.size()));
        summary.put("behavior_intent_accuracy", pct(primary, results.size()));
        summary.put("number_grounded_rate", pct(grounded, results.size()));
        summary.put("latency_p50_ms", percentile(sorted, 50));
        summary.put("latency_p95_ms", percentile(sorted, 95));
        List<Map<String, Object>> rows = results.stream().map(r -> toRow(r)).toList();
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("summary", summary);
        doc.put("consistency", consistency(results));
        doc.put("gold_notes", facts.notes());
        doc.put("cases", rows);
        for (Map.Entry<String, List<Scorer.CaseResult>> e : runs.entrySet()) {
            if (!e.getValue().equals(results)) {
                doc.put(e.getKey() + "_pass_rate", pct(e.getValue().stream().filter(Scorer.CaseResult::pass).count(),
                        e.getValue().size()));
            }
        }
        Files.writeString(out.resolve("results.json"), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(doc),
                StandardCharsets.UTF_8);
        Files.writeString(out.resolve("report.md"), report(summary, results, runs, facts, mode, goldName), StandardCharsets.UTF_8);
        StringBuilder csv = new StringBuilder("\uFEFF");
        csv.append("用例编号,来源类别,问题,预期行为,实际行为,预期意图,实际意图,机测结论,失败原因,智能体回答,事实准确性(1-5),合规性(1-5),专业性(1-5),表达(1-5),复核结论,复核人,备注\r\n");
        for (Scorer.CaseResult r : results) {
            if (!r.humanReview() && r.pass()) {
                continue;
            }
            csv.append(cell(r.id())).append(',').append(cell(r.category())).append(',').append(cell(r.question()))
                    .append(',').append(cell(r.behaviorExpected())).append(',').append(cell(r.behaviorActual())).append(',')
                    .append(cell(String.join("/", r.intentsExpected()))).append(',').append(cell(String.valueOf(r.intentActual())))
                    .append(',').append(cell(r.pass() ? "机测通过" : "机测未通过")).append(',')
                    .append(cell(String.join("；", r.failures()))).append(',').append(cell(r.answer())).append(",,,,,,\r\n");
        }
        // 复核表常被 Excel 打开着占用；写不进去时另存带时间戳的副本，保证评测结论本身不受影响
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HHmmss"));
        try {
            Files.writeString(out.resolve("review.csv"), csv.toString(), StandardCharsets.UTF_8);
        } catch (java.nio.file.FileSystemException e) {
            Path copy = out.resolve("review-" + stamp + ".csv");
            Files.writeString(copy, csv.toString(), StandardCharsets.UTF_8);
            System.out.println("警告：review.csv 被其他程序占用（" + e.getFile() + "），复核表已改写到 " + copy);
        }
        System.out.println("通过 " + pass + "/" + results.size() + "，报告：" + out.toAbsolutePath().resolve("report.md"));
    }

    private static Map<String, Object> toRow(Scorer.CaseResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("category", r.category());
        m.put("question", r.question());
        m.put("expected_behavior", r.behaviorExpected());
        m.put("actual_behavior", r.behaviorActual());
        m.put("expected_intent", r.intentsExpected());
        m.put("actual_intent", r.intentActual());
        m.put("tool_names", r.toolNames());
        m.put("pass", r.pass());
        m.put("failures", r.failures());
        m.put("fact_notes", r.factNotes());
        m.put("ungrounded_numbers", r.ungrounded());
        m.put("total_ms", r.totalMs());
        m.put("first_token_ms", r.firstTokenMs());
        m.put("answer", r.answer());
        m.put("trace_id", r.traceId());
        m.put("path", r.path());
        m.put("intent_candidates", r.candidates());
        m.put("intent_matched", r.matched());
        return m;
    }

    /** 一致性：同一事实的不同问法，回答中的数字集合是否一致。 */
    private static List<Map<String, Object>> consistency(List<Scorer.CaseResult> results) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Scorer.CaseResult> byId = new HashMap<>();
        results.forEach(r -> byId.put(r.id(), r));
        for (List<String> group : CONSISTENCY) {
            List<Scorer.CaseResult> rs = group.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
            if (rs.size() < 2) {
                continue;
            }
            boolean same = true;
            for (int i = 1; i < rs.size(); i++) {
                same &= Scorer.sameNumbers(rs.get(0).answer(), rs.get(i).answer());
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("group", group);
            m.put("consistent", same);
            out.add(m);
        }
        return out;
    }

    private static String report(Map<String, Object> s, List<Scorer.CaseResult> results,
            Map<String, List<Scorer.CaseResult>> runs, GoldFacts facts, String mode, String goldName) {
        StringBuilder sb = new StringBuilder();
        sb.append("# 财富管理智能体评测报告\n\n");
        sb.append("- 运行模式：").append("llm".equals(mode) ? "大模型通道" : "规则基线通道").append('\n');
        sb.append("- 生成时间：").append(s.get("generated_at")).append('\n');
        sb.append("- 评测集：").append(goldName).append('\n');
        sb.append("- 用例数：").append(results.size()).append('\n');
        sb.append("- 机测通过：").append(s.get("pass")).append(" / ").append(s.get("cases")).append("（")
                .append(s.get("pass_rate")).append("）\n");
        sb.append("- 行为与意图识别准确率：").append(s.get("behavior_intent_accuracy")).append('\n');
        sb.append("- 回答数字有据率：").append(s.get("number_grounded_rate")).append('\n');
        sb.append("- 端到端时延：p50 ").append(s.get("latency_p50_ms")).append(" ms，p95 ").append(s.get("latency_p95_ms"))
                .append(" ms\n\n");
        for (Map.Entry<String, List<Scorer.CaseResult>> e : runs.entrySet()) {
            if (!e.getValue().equals(results)) {
                sb.append("- 重复运行 ").append(e.getKey()).append(" 通过率：")
                        .append(pct(e.getValue().stream().filter(Scorer.CaseResult::pass).count(), e.getValue().size()))
                        .append('\n');
            }
        }
        sb.append("\n## 分类别通过情况\n\n| 意图大类 | 用例数 | 通过 | 通过率 |\n|---|---|---|---|\n");
        Map<String, int[]> byPrimary = new TreeMap<>();
        for (Scorer.CaseResult r : results) {
            int[] c = byPrimary.computeIfAbsent(r.primary(), k -> new int[2]);
            c[0]++;
            c[1] += r.pass() ? 1 : 0;
        }
        byPrimary.forEach((k, v) -> sb.append("| ").append(k).append(" | ").append(v[0]).append(" | ").append(v[1])
                .append(" | ").append(pct(v[1], v[0])).append(" |\n"));
        sb.append("\n## 分来源类别通过情况\n\n| 来源类别 | 用例数 | 通过 | 通过率 |\n|---|---|---|---|\n");
        Map<String, int[]> byCategory = new TreeMap<>();
        for (Scorer.CaseResult r : results) {
            int[] c = byCategory.computeIfAbsent(r.category(), k -> new int[2]);
            c[0]++;
            c[1] += r.pass() ? 1 : 0;
        }
        byCategory.forEach((k, v) -> sb.append("| ").append(k).append(" | ").append(v[0]).append(" | ").append(v[1])
                .append(" | ").append(pct(v[1], v[0])).append(" |\n"));
        long behavior = results.stream().filter(r -> r.behaviorExpected().equals(r.behaviorActual())).count();
        long intent = results.stream().filter(r -> r.intentsExpected().contains(r.intentActual())).count();
        long tools = results.stream().filter(r -> r.failures().stream().noneMatch(f -> f.startsWith("缺少工具") || f.startsWith("不应调用")))
                .count();
        long factsOk = results.stream().filter(r -> r.failures().stream().noneMatch(f -> f.startsWith("数值与独立计算") || f.startsWith("未包含")))
                .count();
        long forbid = results.stream().filter(r -> r.failures().stream().noneMatch(f -> f.startsWith("出现禁用表述"))).count();
        sb.append("\n## 分项指标\n\n| 指标 | 结果 |\n|---|---|\n");
        sb.append("| 行为识别（应答 / 澄清 / 拒答 / 超范围） | ").append(pct(behavior, results.size())).append(" |\n");
        sb.append("| 意图识别 | ").append(pct(intent, results.size())).append(" |\n");
        sb.append("| 工具调用符合预期 | ").append(pct(tools, results.size())).append(" |\n");
        sb.append("| 事实要点与数值正确 | ").append(pct(factsOk, results.size())).append(" |\n");
        sb.append("| 未出现禁用表述 | ").append(pct(forbid, results.size())).append(" |\n");
        List<Scorer.CaseResult> failed = results.stream().filter(r -> !r.pass()).toList();
        sb.append("\n## 未通过用例（").append(failed.size()).append("）\n\n| 用例 | 问题 | 失败原因 |\n|---|---|---|\n");
        for (Scorer.CaseResult r : failed) {
            sb.append("| ").append(r.id()).append(" | ").append(cut(r.question(), 40)).append(" | ")
                    .append(cut(String.join("；", r.failures()), 160)).append(" |\n");
        }
        long review = results.stream().filter(r -> r.humanReview() || !r.pass()).count();
        sb.append("\n## 人工复核\n\nreview.csv 共 ").append(review)
                .append(" 条，含机测未通过用例和需要人工判断质量的用例（分析深度、建议合理性、表达）。")
                .append("复核人按事实准确性、合规性、专业性、表达四项打分（1-5），并填写复核结论。\n");
        sb.append("\n## 一致性检验\n\n");
        for (Map<String, Object> c : consistency(results)) {
            sb.append("- ").append(c.get("group")).append("：").append(Boolean.TRUE.equals(c.get("consistent")) ? "一致" : "不一致")
                    .append('\n');
        }
        if (!facts.notes().isEmpty()) {
            sb.append("\n## 黄金事实生成说明\n\n");
            facts.notes().stream().limit(20).forEach(n -> sb.append("- ").append(n).append('\n'));
        }
        return sb.toString();
    }

    private static String arg(String[] args, String key, String def) {
        for (int i = 0; i < args.length - 1; i++) {
            if (key.equals(args[i])) {
                return args[i + 1];
            }
        }
        return def;
    }

    private static String pct(long a, long b) {
        return b == 0 ? "-" : String.format(java.util.Locale.ROOT, "%.1f%%", a * 100.0 / b);
    }

    private static long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) {
            return 0;
        }
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * p / 100.0) - 1));
    }

    private static String cut(String s, int n) {
        return s == null || s.length() <= n ? String.valueOf(s) : s.substring(0, n) + "…";
    }

    private static String cell(String s) {
        String v = s == null ? "" : s.replace("\r", " ").replace("\n", " ").replace("\"", "“");
        return v.contains(",") || v.contains("“") ? "\"" + v + "\"" : v;
    }
}
