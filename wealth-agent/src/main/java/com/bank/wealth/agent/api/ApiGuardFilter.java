package com.bank.wealth.agent.api;

import com.bank.wealth.agent.config.AgentProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 接口防护：先按客户端地址限流，再校验接口密钥。在控制器之前执行，被拒绝的请求不进入问答流程，也不消耗模型额度。
 * 密钥留空时不校验密钥；每分钟请求数配置为 0 时不限流。健康检查和跨域预检请求不受限制。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ApiGuardFilter extends OncePerRequestFilter {
    /** 接口密钥所在的请求头。 */
    public static final String API_KEY_HEADER = "X-API-Key";

    private static final Logger log = LoggerFactory.getLogger(ApiGuardFilter.class);
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final byte[] apiKey;
    private final boolean trustForwardedFor;
    private final IpRateLimiter limiter;

    @Autowired
    public ApiGuardFilter(AgentProperties props) {
        this(props, System::nanoTime);
    }

    ApiGuardFilter(AgentProperties props, LongSupplier clock) {
        this.apiKey = props.getApiKey().trim().getBytes(StandardCharsets.UTF_8);
        this.trustForwardedFor = props.isRateLimitTrustForwardedFor();
        this.limiter = new IpRateLimiter(props.getRateLimitPerMinute(), WINDOW, clock);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // 浏览器的跨域预检不带自定义请求头；健康检查供探活使用，两者都不受限
        return !path.startsWith("/api/") || "OPTIONS".equals(request.getMethod()) || "/api/healthz".equals(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String client = clientAddress(request);
        if (!limiter.tryAcquire(client)) {
            response.setHeader("Retry-After", String.valueOf(limiter.retryAfterSeconds(client)));
            log.warn("请求被限流：客户端={}，路径={}", client, request.getRequestURI());
            reject(response, HttpStatus.TOO_MANY_REQUESTS.value(), "RATE_LIMITED", "请求过于频繁，请稍后再试");
            return;
        }
        if (apiKey.length > 0 && !MessageDigest.isEqual(apiKey, headerKey(request))) {
            log.warn("接口密钥校验失败：客户端={}，路径={}", client, request.getRequestURI());
            reject(response, HttpStatus.UNAUTHORIZED.value(), "UNAUTHORIZED", "缺少或错误的接口密钥");
            return;
        }
        chain.doFilter(request, response);
    }

    /** 默认按 TCP 连接的对端地址计数。服务只经由可信网关对外提供时，可改为取 X-Forwarded-For 里的第一个地址。 */
    private String clientAddress(HttpServletRequest request) {
        if (trustForwardedFor) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null) {
                for (String part : forwarded.split(",")) {
                    String address = part.trim();
                    if (!address.isEmpty()) {
                        return address;
                    }
                }
            }
        }
        return request.getRemoteAddr();
    }

    private static byte[] headerKey(HttpServletRequest request) {
        String value = request.getHeader(API_KEY_HEADER);
        return value == null ? new byte[0] : value.trim().getBytes(StandardCharsets.UTF_8);
    }

    private static void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getOutputStream().write(("{\"error\":\"" + code + "\",\"message\":\"" + message + "\"}")
                .getBytes(StandardCharsets.UTF_8));
    }
}
