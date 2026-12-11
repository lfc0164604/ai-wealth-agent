package com.bank.wealth.agent.api;

import com.bank.wealth.agent.config.AgentStack;
import com.bank.wealth.agent.skill.SkillLibraries;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 运维与回放接口：执行记录、调用链明细、意图矩阵、技能清单。 */
@RestController
@RequestMapping("/api")
public class RunController {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final AgentStack stack;

    public RunController(AgentStack stack) {
        this.stack = stack;
    }

    /** 执行记录列表；带 sessionId 时只返回该会话的记录（按时间倒序）。 */
    @GetMapping("/runs")
    public Map<String, Object> runs(@RequestParam(value = "limit", defaultValue = "50") int limit,
            @RequestParam(value = "sessionId", required = false) String sessionId) {
        log.info("查询执行记录：会话={}，最近 {} 条", sessionId, limit);
        return Map.of("runs", stack.records().history(limit, sessionId), "mode", stack.mode());
    }

    /** 调用链明细：意图候选、技能加载、模型调用、工具调用及耗时。 */
    @GetMapping("/runs/{traceId}")
    public Map<String, Object> run(@PathVariable("traceId") String traceId) {
        log.info("查询调用链明细：{}", traceId);
        return stack.records().find(traceId).orElseThrow(() -> new NotFound(traceId));
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(RunController.class);

    @GetMapping("/intents")
    public Map<String, Object> intents() {
        try (var in = getClass().getResourceAsStream("/intent-matrix.json")) {
            return MAPPER.readValue(in, new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalStateException("意图矩阵读取失败", e);
        }
    }

    @GetMapping("/skills")
    public Map<String, Object> skills() {
        return Map.of("skill_dir", stack.props().getSkillDir(), "skills", SkillLibraries.names(stack.skills()), "mode",
                stack.mode(), "agents", stack.experts().agents());
    }

    /** 可服务的客户清单，供页面选择“当前服务客户”；数据来自测试数据目录下的 customers.json。 */
    @GetMapping("/customers")
    public List<Map<String, Object>> customers() throws java.io.IOException {
        var root = com.bank.wealth.agent.config.AgentProperties.resolve(stack.props().getDataDir()).resolve("customers.json");
        try (var in = java.nio.file.Files.newInputStream(root)) {
            List<Map<String, Object>> out = new java.util.ArrayList<>();
            for (var c : MAPPER.readTree(in)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("customerId", c.path("customerId").asText());
                m.put("name", text(c, "name"));
                m.put("riskLevel", text(c, "riskLevel"));
                m.put("riskProfile", text(c, "riskProfile"));
                out.add(m);
            }
            return out;
        }
    }

    @GetMapping("/healthz")
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "UP");
        m.put("mode", stack.mode());
        return m;
    }

    /** 客户资料里的风险等级、风险画像可能为空，空值返回空串而不是字符串 "null"。 */
    private static String text(com.fasterxml.jackson.databind.JsonNode node, String field) {
        var v = node.get(field);
        return v == null || v.isNull() ? "" : v.asText();
    }

    public static final class NotFound extends RuntimeException {
        public NotFound(String traceId) {
            super("未找到执行记录: " + traceId);
        }
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(NotFound.class)
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NOT_FOUND)
    public Map<String, Object> notFound(NotFound e) {
        return Map.of("error", e.getMessage());
    }
}
