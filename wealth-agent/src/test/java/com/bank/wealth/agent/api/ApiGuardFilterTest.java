package com.bank.wealth.agent.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.wealth.agent.config.AgentProperties;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ApiGuardFilterTest {
    private final AtomicLong clock = new AtomicLong();

    private ApiGuardFilter filter(String apiKey, int perMinute) {
        return filter(apiKey, perMinute, false);
    }

    private ApiGuardFilter filter(String apiKey, int perMinute, boolean trustForwardedFor) {
        AgentProperties props = new AgentProperties();
        props.setApiKey(apiKey);
        props.setRateLimitPerMinute(perMinute);
        props.setRateLimitTrustForwardedFor(trustForwardedFor);
        return new ApiGuardFilter(props, clock::get);
    }

    private static MockHttpServletRequest request(String method, String path) {
        return new MockHttpServletRequest(method, path);
    }

    private static MockHttpServletResponse run(ApiGuardFilter filter, MockHttpServletRequest req) throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }

    private static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void noKeyConfiguredMeansOpenAccess() throws Exception {
        MockHttpServletResponse res = run(filter("", 0), request("GET", "/api/intents"));
        assertEquals(200, res.getStatus());
        assertEquals("", body(res));
    }

    @Test
    void missingOrWrongKeyIsRejected() throws Exception {
        ApiGuardFilter filter = filter("secret-key", 0);
        MockHttpServletResponse missing = run(filter, request("GET", "/api/intents"));
        assertEquals(401, missing.getStatus());
        assertEquals("{\"error\":\"UNAUTHORIZED\",\"message\":\"缺少或错误的接口密钥\"}", body(missing));

        MockHttpServletRequest wrong = request("GET", "/api/intents");
        wrong.addHeader(ApiGuardFilter.API_KEY_HEADER, "wrong");
        assertEquals(401, run(filter, wrong).getStatus());
    }

    @Test
    void correctKeyPasses() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/chat");
        req.addHeader(ApiGuardFilter.API_KEY_HEADER, " secret-key ");
        assertEquals(200, run(filter("secret-key", 0), req).getStatus());
    }

    @Test
    void healthCheckAndPreflightAreNotRestricted() throws Exception {
        ApiGuardFilter filter = filter("secret-key", 1);
        assertEquals(200, run(filter, request("GET", "/api/healthz")).getStatus());
        assertEquals(200, run(filter, request("OPTIONS", "/api/chat")).getStatus());
        // 健康检查不占限流额度
        run(filter, request("GET", "/api/runs"));
        assertEquals(200, run(filter, request("GET", "/api/healthz")).getStatus());
    }

    @Test
    void requestsOverThePerMinuteLimitAreRejectedPerClient() throws Exception {
        ApiGuardFilter filter = filter("", 2);
        assertEquals(200, run(filter, request("GET", "/api/intents")).getStatus());
        assertEquals(200, run(filter, request("GET", "/api/skills")).getStatus());

        MockHttpServletRequest third = request("POST", "/api/chat/stream");
        MockHttpServletResponse res = run(filter, third);
        assertEquals(429, res.getStatus());
        assertEquals("{\"error\":\"RATE_LIMITED\",\"message\":\"请求过于频繁，请稍后再试\"}", body(res));
        assertEquals("60", res.getHeader("Retry-After"));

        // 其他客户端地址不受影响
        MockHttpServletRequest other = request("GET", "/api/intents");
        other.setRemoteAddr("10.0.0.2");
        assertEquals(200, run(filter, other).getStatus());
    }

    @Test
    void limitRecoversAfterTheWindowPasses() throws Exception {
        ApiGuardFilter filter = filter("", 2);
        run(filter, request("GET", "/api/intents"));
        clock.set(java.time.Duration.ofSeconds(30).toNanos());
        run(filter, request("GET", "/api/intents"));
        assertEquals(429, run(filter, request("GET", "/api/intents")).getStatus());

        // 第一条请求已满 60 秒，离开窗口
        clock.set(java.time.Duration.ofSeconds(61).toNanos());
        assertEquals(200, run(filter, request("GET", "/api/intents")).getStatus());
        assertEquals(429, run(filter, request("GET", "/api/intents")).getStatus());
    }

    @Test
    void zeroLimitDisablesRateLimiting() throws Exception {
        ApiGuardFilter filter = filter("", 0);
        for (int i = 0; i < 200; i++) {
            assertEquals(200, run(filter, request("GET", "/api/intents")).getStatus());
        }
    }

    @Test
    void rejectedRequestsStillCountTowardTheLimit() throws Exception {
        ApiGuardFilter filter = filter("secret-key", 2);
        assertEquals(401, run(filter, request("GET", "/api/intents")).getStatus());
        assertEquals(401, run(filter, request("GET", "/api/intents")).getStatus());
        // 密钥错误的重试也计入额度，尝试猜测密钥的请求不会绕过限流
        MockHttpServletRequest right = request("GET", "/api/intents");
        right.addHeader(ApiGuardFilter.API_KEY_HEADER, "secret-key");
        assertEquals(429, run(filter, right).getStatus());
    }

    @Test
    void forwardedForIsUsedOnlyWhenTrusted() throws Exception {
        ApiGuardFilter strict = filter("", 1);
        MockHttpServletRequest a = request("GET", "/api/intents");
        a.addHeader("X-Forwarded-For", "10.0.0.8");
        assertEquals(200, run(strict, a).getStatus());
        MockHttpServletRequest b = request("GET", "/api/intents");
        b.addHeader("X-Forwarded-For", "10.0.0.9");
        // 不信任转发头时，两行请求都按同一个对端地址（127.0.0.1）计数
        assertEquals(429, run(strict, b).getStatus());

        ApiGuardFilter trusting = filter("", 1, true);
        MockHttpServletRequest c = request("GET", "/api/intents");
        c.addHeader("X-Forwarded-For", "10.0.0.8, 10.0.0.1");
        assertEquals(200, run(trusting, c).getStatus());
        MockHttpServletRequest d = request("GET", "/api/intents");
        d.addHeader("X-Forwarded-For", "10.0.0.9, 10.0.0.1");
        assertEquals(200, run(trusting, d).getStatus());
        assertEquals(429, run(trusting, c).getStatus());
    }

    @Test
    void pathsOutsideApiAreNotFiltered() throws Exception {
        ApiGuardFilter filter = filter("secret-key", 1);
        assertEquals(200, run(filter, request("GET", "/actuator/health")).getStatus());
        assertEquals(200, run(filter, request("GET", "/actuator/health")).getStatus());
        assertTrue(filter.shouldNotFilter(request("GET", "/api/healthz")));
    }
}
