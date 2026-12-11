package com.bank.wealth.agent.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.core.model.ExecutionConfig;
import com.bank.wealth.agent.intent.LlmRouterJudge;
import org.junit.jupiter.api.Test;

class RateLimitRetryTest {
    @Test
    void waitsFallBetweenMinAndMax() {
        RateLimitRetry r = new RateLimitRetry(3, 30, 60);
        for (int i = 0; i < 200; i++) {
            long wait = r.waitMillis(1);
            assertTrue(wait >= 30_000 && wait <= 60_000, "等待时间应在 30 到 60 秒之间：" + wait);
        }
        assertEquals(180, r.maxWaitSeconds());
        assertEquals(4, r.attempts());
    }

    @Test
    void noRetryMeansNoWait() {
        RateLimitRetry r = RateLimitRetry.NONE;
        assertEquals(0, r.retries());
        assertEquals(0, r.maxWaitSeconds());
        assertEquals(1, r.attempts());
        assertEquals(0, r.waitMillis(1));
    }

    @Test
    void expertRetryConfigUsesAtLeastRateLimitRetries() {
        RateLimitRetry r = new RateLimitRetry(3, 30, 60);
        ExecutionConfig.Builder b = ExecutionConfig.builder().maxAttempts(2);
        r.applyTo(b);
        ExecutionConfig c = b.build();
        assertEquals(2, c.getMaxAttempts());
        assertEquals(60, c.getInitialBackoff().toSeconds());
        assertEquals(60, c.getMaxBackoff().toSeconds());
        assertEquals(1.0, c.getBackoffMultiplier());
    }

    @Test
    void detectsRateLimitInWrappedExceptions() {
        IllegalArgumentException wrapped = new IllegalArgumentException("外层",
                new java.io.IOException(new io.agentscope.extensions.model.openai.exception.RateLimitException("limited", "1305", "{}")));
        assertTrue(RateLimitRetry.isRateLimit(wrapped));
        assertFalse(RateLimitRetry.isRateLimit(new java.io.IOException(new java.net.ConnectException("refused"))));
        assertFalse(RateLimitRetry.isRateLimit(null));
    }

    /** 智能体层面的重试次数优先于模型上的配置，两处必须一致，否则限流重试次数会被框架默认值覆盖。 */
    @Test
    void agentLevelConfigMatchesModelLevelAttempts() {
        RateLimitRetry r = new RateLimitRetry(3, 30, 60);
        io.agentscope.core.model.ExecutionConfig agentLevel = com.bank.wealth.agent.expert.LlmExpert.modelExecution(r);
        assertEquals(4, agentLevel.getMaxAttempts());
        assertEquals(60, agentLevel.getInitialBackoff().toSeconds());
        assertEquals(1, com.bank.wealth.agent.expert.LlmExpert.modelExecution(RateLimitRetry.NONE).getMaxAttempts());
    }

    /** 本地桩：前 limited 个请求返回 429，其余返回 200。 */
    private static com.sun.net.httpserver.HttpServer stub(java.util.concurrent.atomic.AtomicInteger hits, int limited)
            throws java.io.IOException {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            int n = hits.incrementAndGet();
            boolean rateLimited = n <= limited;
            byte[] out = (rateLimited ? "{\"error\":{\"code\":\"1305\",\"message\":\"rate limited\"}}"
                    : "{\"choices\":[{\"message\":{\"content\":\"PRODUCT_FEE\"}}]}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(rateLimited ? 429 : 200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void judgeRetriesAfterRateLimitThenSucceeds() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        var server = stub(hits, 2);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            LlmRouterJudge judge = new LlmRouterJudge(url, "stub-key", "stub-model", 5,
                    new RateLimitRetry(3, 0, 0));
            var out = judge.judge("费率多少", java.util.List.of(java.util.Map.of("code", "PRODUCT_FEE", "desc", "费率")), java.util.List.of());
            assertEquals(java.util.Optional.of("PRODUCT_FEE"), out);
            assertEquals(3, hits.get(), "前两次被限流，第三次应成功");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void judgeGivesUpAfterRetriesAreUsedUp() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        var server = stub(hits, 100);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var judge = new com.bank.wealth.agent.intent.LlmRouterJudge(url, "stub-key", "stub-model", 5,
                    new RateLimitRetry(2, 0, 0));
            assertTrue(judge.judge("费率多少", java.util.List.of(), java.util.List.of()).isEmpty());
            assertEquals(3, hits.get(), "1 次请求加 2 次重试后应放弃");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void summarizerRetriesAfterRateLimit() throws Exception {
        var hits = new java.util.concurrent.atomic.AtomicInteger();
        var server = stub(hits, 2);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            var summarizer = new com.bank.wealth.agent.session.LlmSessionSummarizer(url, "stub-key", "stub-model", 5,
                    new RateLimitRetry(3, 0, 0));
            assertEquals(java.util.Optional.of("PRODUCT_FEE"),
                    summarizer.summarize(null, java.util.List.<String[]>of(new String[] {"问", "答"})));
            assertEquals(3, hits.get());
        } finally {
            server.stop(0);
        }
    }
}
