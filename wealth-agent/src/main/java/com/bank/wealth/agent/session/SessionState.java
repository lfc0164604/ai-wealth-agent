package com.bank.wealth.agent.session;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** 一次多轮会话的状态：已收集的槽位、上文提到的客户与产品、最近几轮问答。 */
public final class SessionState {
    private final String id;
    /** amount_wan / horizon_months / risk_level / target_return_pct。 */
    private final Map<String, String> slots = new ConcurrentHashMap<>();
    private final Deque<String[]> history = new ArrayDeque<>();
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

    public void addTurn(String question, String answer) {
        history.addLast(new String[] {question, answer});
        while (history.size() > 6) {
            history.removeFirst();
        }
        lastActiveAt = System.currentTimeMillis();
    }

    /** 最近几轮问答，作为跨专家的对话上下文。 */
    public Deque<String[]> recentTurns(int n) {
        Deque<String[]> out = new ArrayDeque<>();
        List<String[]> all = new java.util.ArrayList<>(history);
        for (int i = Math.max(0, all.size() - n); i < all.size(); i++) {
            out.addLast(all.get(i));
        }
        return out;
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
}
