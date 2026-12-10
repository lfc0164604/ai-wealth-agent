package com.bank.wealth.agent.session;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 会话存储。当前为进程内实现并带过期清理；多实例部署时替换为 Redis 实现即可，接口不变。 */
public final class SessionStore {
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final long ttlMs;

    public SessionStore(long ttlSeconds) {
        this.ttlMs = ttlSeconds * 1000;
    }

    public SessionState get(String sessionId) {
        evict();
        String key = sessionId == null || sessionId.isBlank() ? "default" : sessionId;
        return sessions.computeIfAbsent(key, SessionState::new);
    }

    public void reset(String sessionId) {
        sessions.remove(sessionId == null ? "default" : sessionId);
    }

    public int size() {
        return sessions.size();
    }

    private void evict() {
        sessions.entrySet().removeIf(e -> e.getValue().expired(ttlMs));
    }
}
