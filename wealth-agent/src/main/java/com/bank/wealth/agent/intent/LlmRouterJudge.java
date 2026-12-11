package com.bank.wealth.agent.intent;

import com.bank.wealth.agent.config.RateLimitRetry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 监督者的大模型判断：规则把握不准时，让模型在意图清单中选一个意图。
 * 只做一次普通的对话调用，不调用工具，不影响流式输出；模型地址、密钥、模型名与回答用的模型相同。
 */
public final class LlmRouterJudge {
    private static final Logger log = LoggerFactory.getLogger(LlmRouterJudge.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z_]{3,}");
    private static final String SYSTEM = "你是银行财富管理助手的意图分类器。根据理财经理或客户的提问，"
            + "从给定的意图清单中选择最匹配的一个。只输出意图代码，不要输出任何其他内容。";

    private final String endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final RateLimitRetry retry;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public LlmRouterJudge(String baseUrl, String apiKey, String model, long timeoutSeconds) {
        this(baseUrl, apiKey, model, timeoutSeconds, RateLimitRetry.NONE);
    }

    public LlmRouterJudge(String baseUrl, String apiKey, String model, long timeoutSeconds, RateLimitRetry retry) {
        this.endpoint = baseUrl.replaceAll("/+$", "") + "/chat/completions";
        this.apiKey = apiKey;
        this.model = model;
        // 单次请求的超时按限流等待时间放宽，否则等不到重试就先超时
        this.timeout = Duration.ofSeconds(Math.min(timeoutSeconds, 30) + retry.maxWaitSeconds());
        this.retry = retry;
    }

    /**
     * 返回模型选定的意图码。调用失败、超时或模型没有给出代码时返回空，由调用方沿用规则的结论。
     * 返回的代码是否在清单内，由调用方校验。
     */
    public Optional<String> judge(String question, List<Map<String, String>> options, List<String> products) {
        StringBuilder list = new StringBuilder();
        for (Map<String, String> o : options) {
            list.append(o.get("code")).append("：").append(o.get("desc")).append('\n');
        }
        String q = question == null ? "" : question.trim();
        if (q.length() > 500) {
            q = q.substring(0, 500);
        }
        String user = "意图清单（代码：说明）\n" + list
                + "\n问题：" + q + '\n'
                + "\n问题中已识别到的产品：" + (products == null || products.isEmpty() ? "无" : String.join("、", products)) + '\n'
                + "\n要求：问题与财富管理无关或无法归入任何意图时输出 OUT_OF_SCOPE；只是打招呼时输出 GREETING。";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(Map.of("role", "system", "content", SYSTEM), Map.of("role", "user", "content", user)));
        body.put("temperature", 0);
        // 模型可能先输出思考过程再给结论，上限留足，避免结论被截断
        body.put("max_tokens", 1024);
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
                    // 被限流：等一段时间再试；重试次数用完则沿用规则的结论
                    if (retryNo >= retry.retries()) {
                        log.warn("意图判断的模型调用被限流，已重试 {} 次，沿用规则结论：HTTP 429 {}",
                                retryNo, brief(resp.body()));
                        return Optional.empty();
                    }
                    retryNo++;
                    long wait = retry.waitMillis(retryNo);
                    log.warn("意图判断的模型调用被限流（HTTP 429），{} 毫秒后进行第 {}/{} 次重试", wait, retryNo, retry.retries());
                    Thread.sleep(wait);
                    continue;
                }
                if (resp.statusCode() != 200) {
                    log.warn("意图判断的模型调用失败，沿用规则结论：HTTP {} {}", resp.statusCode(), brief(resp.body()));
                    return Optional.empty();
                }
                JsonNode content = MAPPER.readTree(resp.body()).path("choices").path(0).path("message").path("content");
                Matcher m = CODE.matcher(content.asText(""));
                return m.find() ? Optional.of(m.group()) : Optional.empty();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("意图判断的模型调用在等待重试时被中断，沿用规则结论");
            return Optional.empty();
        } catch (Exception e) {
            log.warn("意图判断的模型调用异常，沿用规则结论：{}", e.toString());
            return Optional.empty();
        }
    }

    /** 接口返回的错误信息只截取开头部分写日志。 */
    private static String brief(String body) {
        String one = body == null ? "" : body.replaceAll("\\s+", " ");
        return one.length() > 200 ? one.substring(0, 200) + "..." : one;
    }
}
