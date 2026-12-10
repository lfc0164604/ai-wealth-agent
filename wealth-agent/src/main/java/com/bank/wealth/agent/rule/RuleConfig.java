package com.bank.wealth.agent.rule;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 意图矩阵与合规规则的加载与预编译。 */
public final class RuleConfig {
    // 规则文件由业务人员维护，允许带说明性字段（如 note、example）；未知字段不参与匹配，也不应阻断启动。
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private RuleConfig() {}

    public record IntentRule(String code, String primary, String agent, int priority, String desc,
            List<String> pattern, List<String> strong) {}

    public record IntentMatrix(String version, List<IntentRule> rules) {}

    public record InputRule(String code, String action, List<String> responses) {}

    public record OutputRule(String code, String pattern, String replacement) {}

    public record Compliance(String version,
            @com.fasterxml.jackson.annotation.JsonProperty("input_rules") List<InputRule> inputRules,
            @com.fasterxml.jackson.annotation.JsonProperty("out_of_scope_responses") List<String> outOfScopeResponses,
            @com.fasterxml.jackson.annotation.JsonProperty("greeting_responses") List<String> greetingResponses,
            @com.fasterxml.jackson.annotation.JsonProperty("clarify_templates") Map<String, String> clarifyTemplates,
            @com.fasterxml.jackson.annotation.JsonProperty("output_rules") List<OutputRule> outputRules,
            @com.fasterxml.jackson.annotation.JsonProperty("conclusion_patterns") List<String> conclusionPatterns,
            @com.fasterxml.jackson.annotation.JsonProperty("no_conclusion_notice") String noConclusionNotice) {
        public Compliance {
            // 可选段落缺省时按空处理，避免一份话术配置的遗漏导致整个服务不可用
            inputRules = inputRules == null ? List.of() : inputRules;
            outOfScopeResponses = outOfScopeResponses == null ? List.of() : outOfScopeResponses;
            greetingResponses = greetingResponses == null ? List.of() : greetingResponses;
            clarifyTemplates = clarifyTemplates == null ? Map.of() : clarifyTemplates;
            outputRules = outputRules == null ? List.of() : outputRules;
            conclusionPatterns = conclusionPatterns == null ? List.of() : conclusionPatterns;
        }
    }

    /** 带预编译正则的意图规则。 */
    public record CompiledIntentRule(String code, String primary, String agent, int priority, String desc,
            List<ScoredPattern> patterns) {}

    /** weight：普通模式 1 分，强模式 3 分。 */
    public record ScoredPattern(int weight, Pattern pattern) {}

    public record CompiledCompliance(String version, List<InputRule> inputRules, List<String> outOfScopeResponses,
            List<String> greetingResponses, Map<String, String> clarifyTemplates, List<OutputRule> outputRules,
            List<Pattern> outputPatterns, List<Pattern> conclusionPatterns, String noConclusionNotice) {}

    public static IntentMatrix loadMatrix() {
        return read("/intent-matrix.json", new TypeReference<>() {});
    }

    public static Compliance loadCompliance() {
        return read("/compliance-rules.json", new TypeReference<>() {});
    }

    private static <T> T read(String resource, TypeReference<T> type) {
        try (InputStream in = RuleConfig.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("规则文件缺失: " + resource);
            }
            return MAPPER.readValue(in, type);
        } catch (IOException e) {
            throw new IllegalStateException("规则文件解析失败: " + resource, e);
        }
    }

    public static List<CompiledIntentRule> compile(IntentMatrix matrix) {
        return matrix.rules().stream().map(r -> {
            List<ScoredPattern> p = new java.util.ArrayList<>();
            if (r.pattern() != null) {
                r.pattern().forEach(x -> p.add(new ScoredPattern(1, compilePattern(x, r.code()))));
            }
            if (r.strong() != null) {
                r.strong().forEach(x -> p.add(new ScoredPattern(3, compilePattern(x, r.code()))));
            }
            return new CompiledIntentRule(r.code(), r.primary(), r.agent(), r.priority(), r.desc(), List.copyOf(p));
        }).toList();
    }

    public static CompiledCompliance compile(Compliance c) {
        return new CompiledCompliance(c.version(), c.inputRules(), c.outOfScopeResponses(), c.greetingResponses(),
                c.clarifyTemplates(), c.outputRules(),
                c.outputRules().stream().map(r -> compilePattern(r.pattern(), r.code())).toList(),
                c.conclusionPatterns().stream().map(x -> compilePattern(x, "conclusion")).toList(),
                c.noConclusionNotice());
    }

    static Pattern compilePattern(String regex, String owner) {
        try {
            return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        } catch (PatternSyntaxException e) {
            throw new IllegalStateException("规则 " + owner + " 的正则非法: " + regex, e);
        }
    }
}
