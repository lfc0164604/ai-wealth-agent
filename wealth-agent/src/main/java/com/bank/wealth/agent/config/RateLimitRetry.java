package com.bank.wealth.agent.config;

import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.ModelHttpException;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 模型接口限流（HTTP 429）时的等待与重试策略：每次重试前等待一段时间，避免短时间内反复请求、继续被限流。
 * 重试次数为 0 时表示不重试。
 */
public final class RateLimitRetry {
    /** 不等待、不重试。 */
    public static final RateLimitRetry NONE = new RateLimitRetry(0, 0, 0);

    private final int retries;
    private final long minWaitSeconds;
    private final long maxWaitSeconds;

    public RateLimitRetry(int retries, long minWaitSeconds, long maxWaitSeconds) {
        this.retries = Math.max(0, retries);
        this.minWaitSeconds = Math.max(0, minWaitSeconds);
        this.maxWaitSeconds = Math.max(this.minWaitSeconds, maxWaitSeconds);
    }

    public static RateLimitRetry from(AgentProperties.Model m) {
        return new RateLimitRetry(m.getRateLimitRetries(), m.getRateLimitMinWaitSeconds(), m.getRateLimitMaxWaitSeconds());
    }

    /** 限流后的重试次数（不含第一次请求）。 */
    public int retries() {
        return retries;
    }

    /** 第一次请求加重试的总次数。 */
    public int attempts() {
        return retries + 1;
    }

    /** 全部重试都等满时的总等待秒数；各处调用的超时需要在这个基础上放宽，否则等不到重试就先超时。 */
    public long maxWaitSeconds() {
        return retries * maxWaitSeconds;
    }

    /** 第 retry 次重试（从 1 开始）之前的等待毫秒数，在最小等待与最大等待之间取随机值。 */
    public long waitMillis(int retry) {
        long min = minWaitSeconds * 1000;
        long max = maxWaitSeconds * 1000;
        return min >= max ? min : ThreadLocalRandom.current().nextLong(min, max + 1);
    }

    /** 异常是否为模型接口限流；外层包装过的异常按其根本原因判断。 */
    public static boolean isRateLimit(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ModelHttpException h && Integer.valueOf(429).equals(h.getStatusCode())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 模型框架（agentScope）的重试配置。框架的重试带 ±50% 的固定随机抖动、不能调整，
     * 因此初始等待取最小等待的两倍、以最大等待封顶，实际等待落在最小等待与最大等待之间。
     */
    public void applyTo(ExecutionConfig.Builder b) {
        if (retries > 0) {
            b.initialBackoff(Duration.ofSeconds(Math.min(minWaitSeconds * 2, maxWaitSeconds)))
                    .maxBackoff(Duration.ofSeconds(maxWaitSeconds))
                    .backoffMultiplier(1.0);
        }
    }
}
