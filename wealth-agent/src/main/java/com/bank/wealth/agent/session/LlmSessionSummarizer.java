package com.bank.wealth.agent.session;

import com.bank.wealth.agent.config.RateLimitRetry;
import com.bank.wealth.agent.session.SessionState;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 长对话摘要：把已超出保留范围的几轮问答并入此前的摘要，供后续提问作为对话上下文。
 * 只做一次普通的对话调用，不调用工具；调用失败时返回空，待摘要的轮次留到下一轮再试。
 */
public final class LlmSessionSummarizer {
    private static final Logger log = LoggerFactory.getLogger(LlmSessionSummarizer.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SYSTEM = "你是银行财富管理助手的对话记录整理员。把新掉出的几轮问答并入此前的摘要，"
            + "写一份新的摘要。保留：客户编号、金额、期限、风险偏好、收益目标、提到的产品、理财经理给出的约束或偏好、"
            + "已经得出的结论。不要加入对话中没有的信息，不要描述整理过程。直接输出摘要正文，不超过 300 字。";

    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final RateLimitRetry retry;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public LlmSessionSummarizer(String baseUrl, String apiKey, String model, long timeoutSeconds) {
        this(baseUrl, apiKey, model, timeoutSeconds, RateLimitRetry.NONE);
    }

    public LlmSessionSummarizer(String baseUrl, String apiKey, String model, long timeoutSeconds, RateLimitRetry retry) {
        this.endpoint = baseUrl.replaceAll("/+$", "") + "/chat/completions";
        this.apiKey = apiKey;
        this.model = model;
        // 单次请求的超时按限流等待时间放宽，否则等不到重试就先超时
        this.timeout = Duration.ofSeconds(Math.min(timeoutSeconds, 30) + retry.maxWaitSeconds());
        this.retry = retry;
    }

    /** 返回新的摘要；调用失败、超时或模型没有给出内容时返回空。 */
    public Optional<String> summarize(String previousSummary, List<String[]> turns) {
        StringBuilder added = new StringBuilder();
        for (String[] t : turns) {
            added.append("问：").append(cut(t[0], 300)).append('\n');
            added.append("答：").append(cut(t[1], 600)).append('\n');
        }
        String user = (previousSummary == null || previousSummary.isBlank() ? "此前没有摘要。" : "此前摘要：\n" + previousSummary)
                + "\n\n新掉出的问答：\n" + added + "\n请输出合并后的新摘要。";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(Map.of("role", "system", "content", SYSTEM), Map.of("role", "user", "content", user)));
        body.put("temperature", 0);
        // 模型可能先输出思考过程再给结论，上限留足，避免结论被截断
        body.put("max_tokens", 2048);
        try {
            int retryNo = 0;
            while (true) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(endpoint))
                        .timeout(timeout)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() == 429) {
                    // 被限流：等一段时间再试；重试次数用完则本轮不更新摘要，待摘要的轮次留到下一轮
                    if (retryNo >= retry.retries()) {
                        log.warn("对话摘要的模型调用被限流，已重试 {} 次，本轮不更新摘要：HTTP 429 {}", retryNo, brief(resp.body()));
                        return Optional.empty();
                    }
                    retryNo++;
                    long wait = retry.waitMillis(retryNo);
                    log.warn("对话摘要的模型调用被限流（HTTP 429），{} 毫秒后进行第 {}/{} 次重试", wait, retryNo, retry.retries());
                    Thread.sleep(wait);
                    continue;
                }
                if (resp.statusCode() != 200) {
                    log.warn("对话摘要的模型调用失败，本轮不更新摘要：HTTP {} {}", resp.statusCode(), brief(resp.body()));
                    return Optional.empty();
                }
                String content = MAPPER.readTree(resp.body()).path("choices").path(0).path("message").path("content").asText("");
                return content.isBlank() ? Optional.empty() : Optional.of(content.trim());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("对话摘要的模型调用在等待重试时被中断，本轮不更新摘要");
            return Optional.empty();
        } catch (Exception e) {
            log.warn("对话摘要的模型调用异常，本轮不更新摘要：{}", e.toString());
            return Optional.empty();
        }
    }

    /** 接口返回的错误信息只截取开头部分写日志。 */
    private static String brief(String body) {
        String one = body == null ? "" : body.replaceAll("\\s+", " ");
        return one.length() > 200 ? one.substring(0, 200) + "..." : one;
    }

    private static String cut(String s, int max) {
        if (s == null) {
            return "";
        }
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > max ? one.substring(0, max) + "..." : one;
    }
}
