package com.bank.wealth.agent.orchestrator;

import com.bank.wealth.agent.expert.Expert;
import com.bank.wealth.agent.expert.Expert.Output;
import com.bank.wealth.agent.expert.Expert.Request;
import com.bank.wealth.agent.collab.CollaborationChain;
import com.bank.wealth.agent.expert.ExpertRegistry;
import com.bank.wealth.agent.guard.ComplianceGuard;
import com.bank.wealth.agent.guard.ComplianceGuard.Decision;
import com.bank.wealth.agent.guard.ComplianceGuard.OutputDecision;
import com.bank.wealth.agent.intent.IntentRouter;
import com.bank.wealth.agent.intent.IntentRouter.RouteDecision;
import com.bank.wealth.agent.intent.LlmRouterJudge;
import com.bank.wealth.agent.mcp.McpToolGateway.ToolFailure;
import com.bank.wealth.agent.rule.RuleConfig.CompiledCompliance;
import com.bank.wealth.agent.session.SessionState;
import com.bank.wealth.agent.session.LlmSessionSummarizer;
import com.bank.wealth.agent.session.SessionStore;
import com.bank.wealth.agent.slot.SlotFiller;
import com.bank.wealth.agent.slot.SlotFiller.Slots;
import com.bank.wealth.agent.trace.RunRecordStore;
import com.bank.wealth.agent.trace.TraceCollector;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * 编排器：每次问答依次经过 意图识别 -> 输入护栏 -> 槽位澄清 -> 专家智能体 -> 输出护栏 -> 执行记录。
 * 每一步的结果都写入同一条调用链，便于逐题回放“为什么这样回答”。
 */
public final class Orchestrator {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Answer(String traceId, String sessionId, String question, String answer, String intentCode, String primary,
            String agent, double confidence, String path, String status, String guardrail, List<String> citations,
            List<String> toolNames, List<String> ungroundedNumbers, Map<String, Object> trace) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("trace_id", traceId);
            m.put("session_id", sessionId);
            m.put("question", question);
            m.put("answer", answer);
            m.put("intent_code", intentCode);
            m.put("intent_primary", primary);
            m.put("agent", agent);
            m.put("confidence", confidence);
            m.put("path", path);
            m.put("status", status);
            m.put("guardrail", guardrail);
            m.put("citations", citations);
            m.put("tool_names", toolNames);
            m.put("ungrounded_numbers", ungroundedNumbers);
            m.put("trace", trace);
            return m;
        }
    }

    private final IntentRouter router;
    private final ComplianceGuard guard;
    private final SlotFiller slots;
    private final SessionStore sessions;
    private final ExpertRegistry experts;
    private final RunRecordStore records;
    private final Map<String, String> clarifyTemplates;
    private final int historyTurns;
    /** 规则把握不准时替规则判断意图的大模型；未配置模型时为空，全部按规则判定。 */
    private final LlmRouterJudge judge;
    /** 长对话中把超出保留范围的轮次整理成摘要的模型；未配置时为空，不产生摘要。 */
    private final LlmSessionSummarizer summarizer;
    /** 后台生成对话摘要的线程；守护线程，服务停止时随之结束。 */
    private final ExecutorService summaryExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "session-summary");
        t.setDaemon(true);
        return t;
    });
    /** 正在后台生成摘要的会话。 */
    private final Set<String> summarizing = ConcurrentHashMap.newKeySet();

    public Orchestrator(IntentRouter router, CompiledCompliance compliance, SlotFiller slots, SessionStore sessions,
            ExpertRegistry experts, RunRecordStore records, int historyTurns) {
        this(router, compliance, slots, sessions, experts, records, historyTurns, null);
    }

    public Orchestrator(IntentRouter router, CompiledCompliance compliance, SlotFiller slots, SessionStore sessions,
            ExpertRegistry experts, RunRecordStore records, int historyTurns, LlmRouterJudge judge) {
        this(router, compliance, slots, sessions, experts, records, historyTurns, judge, null);
    }

    /** summarizer：长对话中把超出保留范围的轮次整理成摘要；未配置模型时为空，不产生摘要。 */
    public Orchestrator(IntentRouter router, CompiledCompliance compliance, SlotFiller slots, SessionStore sessions,
            ExpertRegistry experts, RunRecordStore records, int historyTurns, LlmRouterJudge judge,
            LlmSessionSummarizer summarizer) {
        this.router = router;
        this.guard = new ComplianceGuard(compliance);
        this.slots = slots;
        this.sessions = sessions;
        this.experts = experts;
        this.records = records;
        this.clarifyTemplates = compliance.clarifyTemplates() == null ? Map.of() : compliance.clarifyTemplates();
        this.historyTurns = historyTurns;
        this.judge = judge;
        this.summarizer = summarizer;
    }

    public Answer ask(String sessionId, String question) {
        return ask(sessionId, question, null);
    }

    public Answer ask(String sessionId, String question, Consumer<String> onDelta) {
        return ask(sessionId, question, onDelta, null);
    }

    /** defaultCustomerId：页面上选定的当前服务客户；问题里没有写客户编号时使用。 */
    public Answer ask(String sessionId, String question, Consumer<String> onDelta, String defaultCustomerId) {
        String q = question == null ? "" : question.trim();
        long startedAt = System.nanoTime();
        TraceCollector trace = new TraceCollector("run-" + UUID.randomUUID());
        SessionState session = sessions.get(sessionId);

        // 1. 意图识别；没有命中且处于多轮对话中时，视为对上一问的追问；没有上文则按超出范围处理
        RouteDecision route = router.route(q);
        boolean followUp = false;
        log.info("[{}] 意图识别：{}（命中：{}，候选得分：{}）", trace.traceId(), route.code(), route.matchedPatterns(),
                route.topCandidates());
        // 规则把握不准时交给大模型在意图清单中判断。红线已由规则判定，不会走到这里；
        // 处于多轮对话中的追问沿用上文，不重复判断。模型调用失败或给出清单外的意图时沿用规则结论。
        if (judge != null && IntentRouter.uncertain(route) && session.lastIntentCode() == null
                && !route.code().startsWith("RED_LINE_") && !CollaborationChain.INTENT.equals(route.code())) {
            log.info("[{}] 规则把握不准，交由大模型判断意图", trace.traceId());
            Optional<String> picked = judge.judge(q, router.judgeOptions(), route.productsMentioned()).filter(router::hasIntent);
            if (picked.isPresent()) {
                log.info("[{}] 大模型判定意图：{}", trace.traceId(), picked.get());
                route = router.rejudge(route, picked.get());
            } else {
                log.info("[{}] 大模型未给出清单内的意图，沿用规则结论", trace.traceId());
            }
        }
        if ("UNKNOWN".equals(route.code()) && session.lastIntentCode() != null) {
            log.info("[{}] 未识别出意图，按上一轮意图 {} 处理（追问）", trace.traceId(), session.lastIntentCode());
            route = new RouteDecision(session.lastIntentCode(), session.lastPrimary(),
                    agentOf(session.lastPrimary()), 0.3, route.matchedPatterns(), route.topCandidates(),
                    route.productsMentioned().isEmpty() ? session.lastProducts() : route.productsMentioned());
            followUp = true;
        } else if ("UNKNOWN".equals(route.code())) {
            route = new RouteDecision("OUT_OF_SCOPE", "COMMON", "general", 0.0, route.matchedPatterns(),
                    route.topCandidates(), route.productsMentioned());
        }

        // 2. 输入护栏：红线问题、超出范围、问候不进入模型
        Decision in = guard.checkInput(q, route);
        if (in.blocked()) {
            log.warn("[{}] 输入护栏拦截：{}（{}），问题=\"{}\"", trace.traceId(), route.code(), in.action(), brief(q));
            return finish(trace, session, q, route, in.text(), "input_guard", in.action(), in.code(), List.of());
        }

        // 3. 槽位：抽取并并入会话；客户与产品在本轮没有提到时沿用上文
        slots.extract(q).toMap().forEach(session::putSlot);
        String customerId = IntentRouter.extractCustomerId(q);
        if (customerId == null && defaultCustomerId != null && !defaultCustomerId.isBlank()) {
            customerId = defaultCustomerId;
        }
        if (customerId == null && followUp) {
            customerId = session.lastCustomerId();
        }
        if (customerId != null) {
            session.setLastCustomerId(customerId);
        }
        List<String> products = route.productsMentioned();
        // 问题里没有点名产品时沿用上一轮提到的产品（“那托管费呢？”）；只对产品类意图生效，避免把旧产品带进无关问题
        if (products.isEmpty() && (followUp || "PRODUCT".equals(route.primary()))) {
            products = session.lastProducts();
        }
        if (!products.isEmpty()) {
            session.setLastProducts(products);
        }
        Map<String, String> merged = session.slots();

        String status = "ANSWER";
        String path;
        String text;
        if (("ALLOC_RECOMMEND".equals(route.code()) || CollaborationChain.INTENT.equals(route.code()))
                && needClarify(session, customerId, q)) {
            text = clarifyText(session, customerId, q);
            status = "CLARIFY";
            path = "clarify";
            log.info("[{}] 信息不足，先澄清（客户={}，已有槽位={}）", trace.traceId(), customerId, merged);
            emit(text, onDelta);
        } else {
            String agent = route.agent();
            Request req = new Request(q, route, customerId, products, merged, dialogueContext(session));
            // 综合配置需求走协作链：投研 -> 产品筛选 -> 配置建议依次接力；单点问题直接分派给对应的子智能体
            boolean chain = CollaborationChain.INTENT.equals(route.code());
            Expert expert = experts.get(agent);
            path = chain ? CollaborationChain.path(experts.mode()) : "expert:" + agent + ":" + experts.mode();
            long expertStart = System.nanoTime();
            if (chain) {
                log.info("[{}] 分派协作链：{}（通道={}，客户={}）", trace.traceId(), CollaborationChain.agentsPath(), experts.mode(),
                        customerId);
            } else {
                log.info("[{}] 分派子智能体 {}（通道={}，客户={}，产品={}）", trace.traceId(), agent, experts.mode(), customerId,
                        products);
            }
            try {
                Output out = chain ? CollaborationChain.run(req, experts, trace, delta -> emit(delta, onDelta))
                        : expert.answer(req, trace, delta -> emit(delta, onDelta));
                text = out.text();
                log.info("[{}] 子智能体返回（{}，耗时 {}ms，回答 {} 字）", trace.traceId(), path,
                        (System.nanoTime() - expertStart) / 1_000_000, text.length());
                if (out.citations() != null && !out.citations().isEmpty()) {
                    text = text + "\n\n引用来源：" + String.join("；", out.citations());
                }
            } catch (ToolFailure e) {
                status = "ERROR";
                log.warn("[{}] 子智能体调用工具失败（{}）：{}", trace.traceId(), e.code(), e.getMessage());
                text = "数据服务暂时无法完成这次查询（" + e.code() + "），请稍后重试，或联系理财经理通过柜台系统查询。";
                emit(text, onDelta);
            } catch (Exception e) {
                status = "ERROR";
                log.error("[{}] 子智能体执行失败", trace.traceId(), e);
                text = "智能体本次未能完成回答，请稍后重试；如持续出现，请联系管理员并提供调用链编号 " + trace.traceId() + "。";
                emit(text, onDelta);
            }
            // 混合问题：可以作答的部分已经回答，命中红线的部分补充对应的拒绝说明
            if (!route.refusedParts().isEmpty() && "ANSWER".equals(status)) {
                for (String red : route.refusedParts()) {
                    Decision d = guard.checkInput(q, new RouteDecision(red, "COMMON", "general", 1.0, List.of(), Map.of(),
                            List.of()));
                    text = text + "\n\n" + d.text();
                    emit("\n\n" + d.text(), onDelta);
                }
            }
        }

        // 4. 输出护栏：禁用表述替换、结论性表述追加提示、数字依据校验
        String guardrail = null;
        OutputDecision od = guard.checkOutput(text);
        if (od.blocked()) {
            guardrail = od.code();
            log.warn("[{}] 输出护栏：{}，已按规则处理", trace.traceId(), od.code());
            text = od.text();
            status = "BLOCKED";
        }
        String notice = guard.conclusionNotice(text);
        if (notice != null) {
            log.info("[{}] 输出护栏：含结论性表述，已追加提示", trace.traceId());
            text = text + "\n\n" + notice;
            guardrail = guardrail == null ? "CONCLUSION_NOTICE" : guardrail;
        }
        List<String> ungrounded = guard.ungroundedNumbers(text, q, trace.evidence(), trace.derivedValues());
        if (!ungrounded.isEmpty()) {
            log.warn("[{}] 输出护栏：{} 处数字没有数据依据：{}", trace.traceId(), ungrounded.size(), ungrounded);
        }
        log.info("[{}] 回答完成：意图={}，状态={}，路径={}，耗时={}ms", trace.traceId(), route.code(), status, path,
                (System.nanoTime() - startedAt) / 1_000_000);
        return finish(trace, session, q, route, text, path, status, guardrail, ungrounded);
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Orchestrator.class);

    /** 日志里的问题摘要：过长或带换行时不便阅读，截断并去掉换行。 */
    private static String brief(String q) {
        String s = q.replaceAll("\\s+", " ");
        return s.length() > 80 ? s.substring(0, 80) + "..." : s;
    }

    private static final java.util.regex.Pattern NEED_LIST = java.util.regex.Pattern
            .compile("(还需要|还缺|需要补充|还需补充|缺少)(哪些|什么)");

    private static final java.util.regex.Pattern CONSTRAINT = java.util.regex.Pattern
            .compile("(回撤|波动|收益|年化)\\s*(小于|低于|不超过|超|超过|高于|不低于)\\s*\\d");

    /**
     * 个性化推荐需要金额、期限、风险偏好三项信息。已知两项及以上时直接作答；
     * 问的是配置比例、报告大纲、通用做法或目标可行性时不依赖金额，不追问。
     */
    private boolean needClarify(SessionState session, String customerId, String q) {
        if (q.contains("比例") || q.contains("大纲") || q.startsWith("如何") || q.startsWith("怎么")) {
            return false;
        }
        // 问“还需要补充哪些信息”本身就是在要一份信息清单，直接列出并按澄清处理
        if (NEED_LIST.matcher(q).find()) {
            return true;
        }
        // 问题里已经给出明确的筛选条件（回撤上限、收益目标、“要求……”）时，直接按条件筛选，不再追问
        if (q.contains("要求") || CONSTRAINT.matcher(q).find()) {
            return false;
        }
        Slots s = merge(session.slots());
        if (s.targetLowPct() != null) {
            return false;
        }
        int known = (s.amountWan() != null ? 1 : 0) + (s.horizonMonths() != null ? 1 : 0)
                + (s.riskLevel() != null || customerId != null ? 1 : 0);
        return known < 2;
    }

    private String clarifyText(SessionState session, String customerId, String q) {
        if (NEED_LIST.matcher(q).find()) {
            return String.valueOf(clarifyTemplates.get("prefix")) + '\n'
                    + "形成完整的配置方案，需要以下信息：\n"
                    + "1. 可投资金额，以及它在客户整体资产中的占比；\n"
                    + "2. 投资期限，以及期间是否需要动用这笔资金；\n"
                    + "3. 风险偏好或风险测评结果；\n"
                    + "4. 投资目标（例如保值、稳健增值）和可接受的最大亏损幅度；\n"
                    + "5. 已持有的产品及成本（用于判断新增配置与现有持仓是否重复）。\n";
        }
        Slots s = merge(session.slots());
        List<String> asks = new ArrayList<>();
        if (s.amountWan() == null) {
            asks.add(clarifyTemplates.get("missing_amount"));
        }
        if (s.horizonMonths() == null) {
            asks.add(clarifyTemplates.get("missing_horizon"));
        }
        if (s.riskLevel() == null && customerId == null) {
            asks.add(clarifyTemplates.get("missing_risk"));
        }
        StringBuilder sb = new StringBuilder(String.valueOf(clarifyTemplates.get("prefix"))).append('\n');
        for (int i = 0; i < asks.size(); i++) {
            sb.append(i + 1).append(". ").append(asks.get(i)).append('\n');
        }
        return sb.append("您可以一次性把这些信息告诉我。").toString();
    }

    private Slots merge(Map<String, String> m) {
        Double amount = null;
        Integer horizon = null;
        Integer risk = null;
        try {
            amount = m.get("amount_wan") == null ? null : Double.valueOf(m.get("amount_wan"));
            horizon = m.get("horizon_months") == null ? null : Integer.valueOf(m.get("horizon_months"));
            risk = m.get("risk_level") == null ? null : Integer.valueOf(m.get("risk_level"));
        } catch (NumberFormatException ignored) {
            // 槽位值由抽取器写入，正常不会出现非数字；出现时按缺失处理，走澄清流程
        }
        Double target = null;
        String t = m.get("target_return_pct");
        if (t != null && t.contains("-")) {
            try {
                target = Double.valueOf(t.substring(0, t.indexOf('-')));
            } catch (NumberFormatException ignored) {
                target = null;
            }
        }
        return new Slots(amount, horizon, "flexible".equals(m.get("liquidity")), risk, m.get("risk_label"), target, target);
    }

    private String dialogueContext(SessionState session) {
        List<String[]> turns = new ArrayList<>(session.recentTurns(historyTurns));
        // 摘要在后台生成，可能还没赶上提问的速度：尚未并入摘要的轮次先带着原文，不因等待摘要而丢失
        List<String[]> waiting = session.pendingSummary();
        String summary = session.summary();
        if (turns.isEmpty() && summary.isEmpty() && waiting.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        // 更早的对话只保留摘要，避免长对话的上下文随轮数增加而丢失
        if (!summary.isEmpty()) {
            sb.append("此前对话摘要：").append(summary).append('\n');
        }
        for (String[] t : waiting.subList(Math.max(0, waiting.size() - SessionState.RECENT_TURNS), waiting.size())) {
            sb.append("更早的对话：用户问 ").append(cut(t[0], 120)).append("；助手答 ").append(cut(t[1], 240)).append('\n');
        }
        for (String[] t : turns) {
            sb.append("用户上一问：").append(cut(t[0], 200)).append('\n');
            sb.append("助手上一答：").append(cut(t[1], 400)).append('\n');
        }
        return sb.toString();
    }

    /**
     * 把已超出保留范围的轮次并入对话摘要。摘要生成失败时这些轮次保留到下一轮再试，不影响本次回答。
     * 模型调用一次需要数秒，所以放在回答返回之后的后台线程执行；同一会话同时只做一个摘要，
     * 上一个还没做完时本轮先不处理，待摘要的轮次留到下一轮。
     */
    private void summarizeAsync(String traceId, SessionState session) {
        if (summarizer == null || session.pendingSummary().isEmpty() || !summarizing.add(session.id())) {
            return;
        }
        summaryExecutor.submit(() -> {
            try {
                summarize(traceId, session);
                sessions.save(session);
            } catch (RuntimeException e) {
                log.warn("[{}] 对话摘要处理异常：会话 {}", traceId, session.id(), e.toString());
            } finally {
                summarizing.remove(session.id());
            }
        });
    }

    private void summarize(String traceId, SessionState session) {
        List<String[]> pending = session.pendingSummary();
        if (pending.isEmpty()) {
            return;
        }
        long start = System.nanoTime();
        boolean updated = summarizer.summarize(session.summary(), pending).map(s -> {
            session.applySummary(s, pending);
            return true;
        }).orElse(false);
        if (updated) {
            log.info("[{}] 对话摘要更新：并入 {} 轮，摘要 {} 字，耗时 {}ms", traceId, pending.size(), session.summary().length(),
                    (System.nanoTime() - start) / 1_000_000);
        }
    }

    private Answer finish(TraceCollector trace, SessionState session, String q, RouteDecision route, String text, String path,
            String status, String guardrail, List<String> ungrounded) {
        trace.markFirstToken();
        session.addTurn(q, text);
        if (!"UNKNOWN".equals(route.code())) {
            session.setLastIntent(route.code(), route.primary());
        }
        summarizeAsync(trace.traceId(), session);
        // 回答已经生成，会话落库失败不影响本次回答，只记录日志
        try {
            sessions.save(session);
        } catch (RuntimeException e) {
            log.error("[{}] 会话状态保存失败：会话 {}", trace.traceId(), session.id(), e);
        }
        List<String> toolNames = trace.toolCalls().stream().map(TraceCollector.ToolCall::tool).distinct().toList();
        Map<String, Object> traceMap = new LinkedHashMap<>(trace.toMap());
        // 意图判定依据随调用链返回，便于评测与运维逐条分析误判
        traceMap.put("intent_candidates", route.topCandidates());
        traceMap.put("intent_matched", route.matchedPatterns());
        traceMap.put("route_decided_by", route.judgedBy());
        Answer a = new Answer(trace.traceId(), session.id(), q, text, route.code(), route.primary(), route.agent(),
                route.confidence(), path, status, guardrail, List.of(), toolNames, ungrounded, traceMap);
        Map<String, Object> run = a.toMap();
        run.put("intent_candidates", route.topCandidates());
        run.put("intent_matched", route.matchedPatterns());
        run.put("route_decided_by", route.judgedBy());
        run.put("products_mentioned", route.productsMentioned());
        run.put("execution_status", status);
        run.put("route_target", route.agent());
        run.put("first_token_ms", trace.firstTokenMs());
        run.put("total_ms", trace.totalMs());
        run.put("model_calls", trace.modelCalls().size());
        run.put("tool_calls", trace.toolCalls().size());
        run.put("skills_loaded", trace.skillsLoaded().size());
        run.put("agents", String.join(",", trace.agents()));
        run.put("detail", toJson(run));
        records.save(run, trace.toolCalls());
        return a;
    }

    private static String toJson(Object o) {
        try {
            return MAPPER.writeValueAsString(o);
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 追问沿用上一轮意图时对应的目标，名称与意图矩阵里的 agent 一致。 */
    private static String agentOf(String primary) {
        return switch (primary) {
            case "PRODUCT" -> "product-insight";
            case "ALLOC" -> "allocation-advisor";
            case "RESEARCH" -> "knowledge-consult";
            default -> "general";
        };
    }

    private static void emit(String text, Consumer<String> onDelta) {
        if (onDelta != null && text != null && !text.isEmpty()) {
            onDelta.accept(text);
        }
    }

    private static String cut(String s, int n) {
        return s == null || s.length() <= n ? String.valueOf(s) : s.substring(0, n) + "……";
    }
}
