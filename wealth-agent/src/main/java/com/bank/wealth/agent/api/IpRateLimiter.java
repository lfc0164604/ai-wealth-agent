package com.bank.wealth.agent.api;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 按客户端地址限流：滑动窗口内每个地址最多放行固定数量的请求，被拒绝的请求不占用额度。
 * 状态保存在内存里，服务重启后重新计数。
 */
final class IpRateLimiter {
    /** 最多记住多少个客户端地址；超过后清理窗口内已经没有请求的地址，避免地址不断变化时内存持续增长。 */
    private static final int MAX_TRACKED_CLIENTS = 10_000;

    private final int limitPerWindow;
    private final long windowNanos;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    IpRateLimiter(int limitPerWindow, Duration window, LongSupplier clock) {
        this.limitPerWindow = limitPerWindow;
        this.windowNanos = window.toNanos();
        this.clock = clock;
    }

    /** limitPerWindow 不大于 0 时不限流。 */
    boolean tryAcquire(String client) {
        if (limitPerWindow <= 0) {
            return true;
        }
        long now = clock.getAsLong();
        Deque<Long> window = hits.computeIfAbsent(client, k -> new ArrayDeque<>());
        boolean allowed;
        synchronized (window) {
            evictExpired(window, now);
            allowed = window.size() < limitPerWindow;
            if (allowed) {
                window.addLast(now);
            }
        }
        if (hits.size() > MAX_TRACKED_CLIENTS) {
            evictIdleClients(now);
        }
        return allowed;
    }

    /** 距离窗口内最早的请求过期还有多少秒，即客户端至少等待多久后可以重试。 */
    long retryAfterSeconds(String client) {
        Deque<Long> window = hits.get(client);
        long now = clock.getAsLong();
        if (window == null) {
            return 0;
        }
        synchronized (window) {
            Long earliest = window.peekFirst();
            if (earliest == null) {
                return 0;
            }
            return Math.max(1, (earliest + windowNanos - now + 999_999_999L) / 1_000_000_000L);
        }
    }

    private void evictExpired(Deque<Long> window, long now) {
        Long first;
        while ((first = window.peekFirst()) != null && now - first >= windowNanos) {
            window.pollFirst();
        }
    }

    private void evictIdleClients(long now) {
        hits.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                evictExpired(e.getValue(), now);
                return e.getValue().isEmpty();
            }
        });
    }
}
