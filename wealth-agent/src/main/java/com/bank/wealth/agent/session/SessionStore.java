package com.bank.wealth.agent.session;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话存储。进程内缓存并带过期清理；配置了会话库时，每轮问答后落库，服务重启后从库中恢复。
 * 多实例部署时替换为 Redis 实现即可，接口不变。
 */
public final class SessionStore {
    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final long ttlMs;
    private final SessionPersistence persistence;

    public SessionStore(long ttlSeconds) {
        this(ttlSeconds, null);
    }

    public SessionStore(long ttlSeconds, SessionPersistence persistence) {
        this.ttlMs = ttlSeconds * 1000;
        this.persistence = persistence;
    }

    public SessionState get(String sessionId) {
        evict();
        String key = key(sessionId);
        SessionState inMemory = sessions.get(key);
        if (inMemory != null) {
            return inMemory;
        }
        return sessions.computeIfAbsent(key, this::load);
    }

    /** 每轮问答结束后调用：刷新内存中的状态并写入会话库。 */
    public void save(SessionState state) {
        sessions.put(key(state.id()), state);
        if (persistence != null) {
            persistence.save(state);
        }
    }

    public void reset(String sessionId) {
        String key = key(sessionId);
        sessions.remove(key);
        if (persistence != null) {
            persistence.delete(key);
        }
    }

    public int size() {
        return sessions.size();
    }

    private SessionState load(String key) {
        if (persistence == null) {
            return new SessionState(key);
        }
        // 已经过期的会话不再恢复，同时清掉库里的记录
        Optional<SessionState> saved = persistence.load(key).filter(s -> !s.expired(ttlMs));
        if (saved.isEmpty()) {
            persistence.delete(key);
            return new SessionState(key);
        }
        return saved.get();
    }

    private static String key(String sessionId) {
        return sessionId == null || sessionId.isBlank() ? "default" : sessionId;
    }

    private void evict() {
        sessions.entrySet().removeIf(e -> e.getValue().expired(ttlMs));
    }
}
