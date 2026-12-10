package com.bank.wealth.mcp.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 工具定义与参数读取的公共支撑。 */
public final class ToolSupport {
    private ToolSupport() {}

    /** 一条原子工具定义。handler 只抛 {@link ToolError} 表达业务性失败。 */
    public record Definition(
            String name,
            String description,
            Map<String, Object> properties,
            List<String> required,
            Handler handler) {}

    @FunctionalInterface
    public interface Handler {
        Object handle(Map<String, Object> args) throws ToolError;
    }
    /** 业务性失败：参数缺失、对象不存在、数据不足等，以结构化错误返回而不是抛 500。 */
    public static final class ToolError extends Exception {
        public final String code;

        public ToolError(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    public static Map<String, Object> prop(String type, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("description", description);
        return m;
    }

    public static Map<String, Object> enumProp(List<String> values, String description) {
        Map<String, Object> m = prop("string", description);
        m.put("enum", values);
        return m;
    }

    public static String str(Map<String, Object> args, String key) {
        Object v = args == null ? null : args.get(key);
        return v == null ? null : String.valueOf(v).trim();
    }

    public static String required(Map<String, Object> args, String key) throws ToolError {
        String v = str(args, key);
        if (v == null || v.isEmpty()) {
            throw new ToolError("missing_argument", "缺少必填参数: " + key);
        }
        return v;
    }

    public static Integer intArg(Map<String, Object> args, String key, Integer def) {
        Object v = args == null ? null : args.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            return def;
        }
        return (int) Double.parseDouble(String.valueOf(v));
    }

    public static Double doubleArg(Map<String, Object> args, String key) {
        Object v = args == null ? null : args.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            return null;
        }
        return Double.parseDouble(String.valueOf(v));
    }

    public static Map<String, Object> error(String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", Map.of("code", code, "message", message));
        m.put("data_source", "MOCK_TEST_DATASET");
        return m;
    }

    public static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    /** 百分比保留四位小数，避免智能体自行换算。 */
    public static Double pct(Double v) {
        return v == null ? null : Math.round(v * 10000d) / 100d;
    }
}
