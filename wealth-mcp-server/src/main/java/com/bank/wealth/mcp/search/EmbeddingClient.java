package com.bank.wealth.mcp.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * OpenAI 兼容的向量化接口（智谱 embedding-3 等）：POST {base-url}/embeddings。
 * 密钥只用于请求头，不会出现在日志里。
 */
public final class EmbeddingClient implements Embedder {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_ATTEMPTS = 3;

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final int dimensions;
    private final Duration timeout;

    public EmbeddingClient(String baseUrl, String apiKey, String model, int dimensions, int timeoutSeconds) {
        this.endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/embeddings");
        this.apiKey = apiKey;
        this.model = model;
        this.dimensions = dimensions;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
    }

    @Override
    public float[][] embed(List<String> texts) throws Failure, InterruptedException {
        ObjectNode req = MAPPER.createObjectNode();
        req.put("model", model);
        if (dimensions > 0) {
            req.put("dimensions", dimensions);
        }
        ArrayNode input = req.putArray("input");
        texts.forEach(input::add);
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(endpoint).timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(req)))
                    .build();
        } catch (IOException e) {
            throw new Failure("向量化请求序列化失败", e);
        }

        String lastError = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                Thread.sleep(Duration.ofSeconds(2L * (attempt - 1)));
            }
            HttpResponse<String> resp;
            try {
                resp = http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                lastError = "嵌入接口不可达: " + e;
                continue;
            }
            if (resp.statusCode() == 200) {
                return parse(resp.body(), texts.size());
            }
            String code = errorCode(resp.body());
            lastError = "嵌入接口返回 HTTP " + resp.statusCode() + " " + code + " " + excerpt(resp.body());
            // 只有限流、并发超限和服务端错误值得重试；密钥错误、余额不足等重试也不会成功
            if (!retryable(resp.statusCode(), code)) {
                break;
            }
        }
        throw new Failure(lastError);
    }

    private static boolean retryable(int status, String code) {
        return status >= 500 || code != null && code.startsWith("13");
    }

    /** 只取响应里的 error.code 与 message，避免把整段响应写进日志。 */
    private static String errorCode(String body) {
        try {
            JsonNode err = MAPPER.readTree(body).path("error");
            return err.path("code").asText(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static String excerpt(String body) {
        try {
            JsonNode err = MAPPER.readTree(body).path("error");
            if (err.hasNonNull("message")) {
                return err.path("message").asText();
            }
        } catch (IOException ignored) {
            // 响应不是 JSON，按原文截取
        }
        return body.length() > 200 ? body.substring(0, 200) : body;
    }

    /** 按返回的 index 归位，不依赖接口的返回顺序。 */
    private static float[][] parse(String body, int expected) throws Failure {
        JsonNode data;
        try {
            data = MAPPER.readTree(body).path("data");
        } catch (IOException e) {
            throw new Failure("嵌入接口响应解析失败", e);
        }
        if (!data.isArray() || data.size() != expected) {
            throw new Failure("嵌入接口返回 " + (data.isArray() ? data.size() : 0) + " 条向量，预期 " + expected);
        }
        float[][] out = new float[expected][];
        for (JsonNode item : data) {
            float[] v = new float[item.path("embedding").size()];
            for (int i = 0; i < v.length; i++) {
                v[i] = item.path("embedding").get(i).floatValue();
            }
            int index = item.path("index").asInt(-1);
            if (index < 0 || index >= expected || v.length == 0) {
                throw new Failure("嵌入接口返回的向量格式不正确");
            }
            out[index] = v;
        }
        return out;
    }
}
