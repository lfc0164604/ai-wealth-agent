package com.bank.wealth.agent.session;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一次多轮会话的状态：已收集的槽位、上文提到的客户与产品、最近几轮问答，以及更早对话的摘要。
 * 最近 {@link #RECENT_TURNS} 轮保留原文；再早的轮次先进入待摘要列表，由摘要替换后不再保留原文。
 * 状态可序列化，服务重启后从会话库恢复。
 */
public final class SessionState {
    /** 保留原文的最近轮数。 */
    public static final int RECENT_TURNS = 6;
    /** 待摘要的轮数上限，摘要一直失败时不无限增长。 */
    private static final int MAX_PENDING = 20;

    private final String id;
    /** amount_wan / horizon_months / risk_level / target_return_pct。 */
    private final Map<String, String> slots = new ConcurrentHashMap<>();
    private final Deque<String[]> history = new ArrayDeque<>();
    /** 已超出保留范围、尚未写入摘要的轮次。 */
    private final Deque<String[]> pendingSummary = new ArrayDeque<>();
    private volatile String summary = "";
    private volatile String lastCustomerId;
    private volatile List<String> lastProducts = List.of();
    private volatile String lastIntentCode;
    private volatile String lastPrimary;
    private volatile long lastActiveAt = System.currentTimeMillis();

    public SessionState(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public Map<String, String> slots() {
        return new LinkedHashMap<>(slots);
    }

    public void putSlot(String key, String value) {
        if (key != null && value != null) {
            slots.put(key, value);
        }
    }

    public String slot(String key) {
        return slots.get(key);
    }

    public synchronized void addTurn(String question, String answer) {
        history.addLast(new String[] {question, answer});
        while (history.size() > RECENT_TURNS) {
            pendingSummary.addLast(history.removeFirst());
        }
        while (pendingSummary.size() > MAX_PENDING) {
            pendingSummary.removeFirst();
        }
        lastActiveAt = System.currentTimeMillis();
    }

    /** 最近几轮问答，作为跨专家的对话上下文。 */
    public synchronized Deque<String[]> recentTurns(int n) {
        Deque<String[]> out = new ArrayDeque<>();
        List<String[]> all = new ArrayList<>(history);
        for (int i = Math.max(0, all.size() - n); i < all.size(); i++) {
            out.addLast(all.get(i));
        }
        return out;
    }

    /** 已超出保留范围、等待并入摘要的轮次（按时间先后）。 */
    public synchronized List<String[]> pendingSummary() {
        return new ArrayList<>(pendingSummary);
    }

    /** 更早对话的摘要；没有摘要时为空字符串。 */
    public String summary() {
        return summary;
    }

    /** 摘要更新成功后，对应的待摘要轮次一并清除。 */
    public synchronized void applySummary(String newSummary, List<String[]> summarizedTurns) {
        summary = newSummary == null ? "" : newSummary.trim();
        for (int i = 0; i < summarizedTurns.size() && !pendingSummary.isEmpty(); i++) {
            pendingSummary.removeFirst();
        }
    }

    public boolean expired(long ttlMs) {
        return System.currentTimeMillis() - lastActiveAt > ttlMs;
    }

    public String lastCustomerId() {
        return lastCustomerId;
    }

    public void setLastCustomerId(String lastCustomerId) {
        if (lastCustomerId != null) {
            this.lastCustomerId = lastCustomerId;
        }
    }

    public List<String> lastProducts() {
        return lastProducts;
    }

    public void setLastProducts(List<String> lastProducts) {
        if (lastProducts != null && !lastProducts.isEmpty()) {
            this.lastProducts = lastProducts;
        }
    }

    public String lastIntentCode() {
        return lastIntentCode;
    }

    public String lastPrimary() {
        return lastPrimary;
    }

    public void setLastIntent(String code, String primary) {
        this.lastIntentCode = code;
        this.lastPrimary = primary;
    }

    /** 序列化为可写入会话库的形式。 */
    public synchronized Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slots", slots());
        m.put("history", new ArrayList<>(history));
        m.put("pending_summary", new ArrayList<>(pendingSummary));
        m.put("summary", summary);
        m.put("last_customer_id", lastCustomerId);
        m.put("last_products", lastProducts);
        m.put("last_intent_code", lastIntentCode);
        m.put("last_primary", lastPrimary);
        m.put("last_active_at", lastActiveAt);
        return m;
    }

    /** 从会话库保存的内容恢复；字段缺失或格式不符时忽略，其余状态仍可用。 */
    public static SessionState fromMap(String id, Map<String, Object> m) {
        SessionState s = new SessionState(id);
        if (m == null) {
            return s;
        }
        if (m.get("slots") instanceof Map<?, ?> slots) {
            slots.forEach((k, v) -> s.putSlot(String.valueOf(k), v == null ? null : String.valueOf(v)));
        }
        for (String key : List.of("history", "pending_summary")) {
            if (m.get(key) instanceof List<?> turns) {
                for (Object t : turns) {
                    String[] pair = pair(t);
                    if (pair != null) {
                        (key.equals("history") ? s.history : s.pendingSummary).addLast(pair);
                    }
                }
            }
        }
        if (m.get("summary") instanceof String summary) {
            s.summary = summary;
        }
        if (m.get("last_customer_id") instanceof String c) {
            s.lastCustomerId = c;
        }
        if (m.get("last_products") instanceof List<?> products) {
            List<String> names = new ArrayList<>();
            products.forEach(p -> names.add(String.valueOf(p)));
            s.setLastProducts(names);
        }
        if (m.get("last_intent_code") instanceof String code && m.get("last_primary") instanceof String primary) {
            s.setLastIntent(code, primary);
        }
        if (m.get("last_active_at") instanceof Number at) {
            s.lastActiveAt = at.longValue();
        }
        return s;
    }

    private static String[] pair(Object turn) {
        if (turn instanceof List<?> t && t.size() == 2 && t.get(0) != null && t.get(1) != null) {
            return new String[] {String.valueOf(t.get(0)), String.valueOf(t.get(1))};
        }
        if (turn instanceof String[] t && t.length == 2) {
            return t;
        }
        return null;
    }
}
