package com.bank.wealth.agent.trace;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 执行记录库：保存意图识别、任务编排（路由目标与执行路径）、工具调用和执行状态，供演示与问题定位时回查。
 */
public final class RunRecordStore {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Connection connection;
    private final Object lock = new Object();

    public RunRecordStore(String jdbcUrl) {
        try {
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection(jdbcUrl);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS run_record (
                          trace_id TEXT PRIMARY KEY,
                          session_id TEXT,
                          question TEXT NOT NULL,
                          intent_code TEXT,
                          intent_primary TEXT,
                          confidence REAL,
                          route_target TEXT,
                          path TEXT NOT NULL,
                          answer TEXT,
                          execution_status TEXT NOT NULL,
                          guardrail TEXT,
                          first_token_ms INTEGER,
                          total_ms INTEGER,
                          model_calls INTEGER,
                          tool_calls INTEGER,
                          skills_loaded TEXT,
                          agents TEXT,
                          detail TEXT,
                          created_at TEXT NOT NULL
                        )""");
                st.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS tool_call_log (
                          id INTEGER PRIMARY KEY AUTOINCREMENT,
                          trace_id TEXT NOT NULL,
                          agent TEXT,
                          tool_name TEXT NOT NULL,
                          start_ms INTEGER,
                          end_ms INTEGER,
                          state TEXT
                        )""");
            }
        } catch (ClassNotFoundException | SQLException e) {
            throw new IllegalStateException("执行记录库初始化失败: " + jdbcUrl, e);
        }
    }

    public void save(Map<String, Object> run, List<TraceCollector.ToolCall> toolCalls) {
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT OR REPLACE INTO run_record(trace_id, session_id, question, intent_code, intent_primary,
                      confidence, route_target, path, answer, execution_status, guardrail, first_token_ms, total_ms,
                      model_calls, tool_calls, skills_loaded, agents, detail, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")) {
                ps.setString(1, str(run.get("trace_id")));
                ps.setString(2, str(run.get("session_id")));
                ps.setString(3, str(run.get("question")));
                ps.setString(4, str(run.get("intent_code")));
                ps.setString(5, str(run.get("intent_primary")));
                ps.setObject(6, run.get("confidence"));
                ps.setString(7, str(run.get("route_target")));
                ps.setString(8, str(run.get("path")));
                ps.setString(9, cut(str(run.get("answer")), 6000));
                ps.setString(10, str(run.get("execution_status")));
                ps.setString(11, str(run.get("guardrail")));
                ps.setObject(12, run.get("first_token_ms"));
                ps.setObject(13, run.get("total_ms"));
                ps.setObject(14, run.get("model_calls"));
                ps.setObject(15, run.get("tool_calls"));
                ps.setString(16, str(run.get("skills_loaded")));
                ps.setString(17, str(run.get("agents")));
                ps.setString(18, str(run.get("detail")));
                ps.setString(19, Instant.now().toString());
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO tool_call_log(trace_id, agent, tool_name, start_ms, end_ms, state) VALUES (?, ?, ?, ?, ?, ?)""")) {
                for (TraceCollector.ToolCall t : toolCalls) {
                    ps.setString(1, str(run.get("trace_id")));
                    ps.setString(2, t.agent());
                    ps.setString(3, t.tool());
                    ps.setLong(4, t.startMs());
                    ps.setLong(5, t.endMs());
                    ps.setString(6, t.state());
                    ps.addBatch();
                }
                ps.executeBatch();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** 供回归对比：返回每次问答的路由与状态字段。 */
    public List<Map<String, Object>> history(int limit) {
        return history(limit, null);
    }

    /** 带会话过滤的执行记录列表：sessionId 为空时不过滤。 */
    public List<Map<String, Object>> history(int limit, String sessionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement("""
                            SELECT trace_id, session_id, question, intent_code, intent_primary, confidence, route_target,
                                   path, execution_status, guardrail, first_token_ms, total_ms, model_calls, tool_calls,
                                   created_at
                            FROM run_record WHERE (? IS NULL OR session_id = ?)
                            ORDER BY rowid DESC LIMIT ?""")) {
                ps.setString(1, sessionId);
                ps.setString(2, sessionId);
                ps.setInt(3, Math.max(1, Math.min(limit, 2000)));
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("trace_id", rs.getString(1));
                        row.put("session_id", rs.getString(2));
                        row.put("question", rs.getString(3));
                        row.put("intent_code", rs.getString(4));
                        row.put("intent_primary", rs.getString(5));
                        row.put("confidence", rs.getObject(6));
                        row.put("route_target", rs.getString(7));
                        row.put("path", rs.getString(8));
                        row.put("execution_status", rs.getString(9));
                        row.put("guardrail", rs.getString(10));
                        row.put("first_token_ms", rs.getObject(11));
                        row.put("total_ms", rs.getObject(12));
                        row.put("model_calls", rs.getObject(13));
                        row.put("tool_calls", rs.getObject(14));
                        row.put("created_at", rs.getString(15));
                        out.add(row);
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    /** 按调用链编号取完整执行记录（含明细 JSON）；不存在时返回空。 */
    public Optional<Map<String, Object>> find(String traceId) {
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement("SELECT detail FROM run_record WHERE trace_id = ?")) {
                ps.setString(1, traceId);
                try (var rs = ps.executeQuery()) {
                    return rs.next() ? Optional.ofNullable(parse(rs.getString(1))) : Optional.empty();
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static Map<String, Object> parse(String json) {
        try {
            return json == null ? Map.of() : MAPPER.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
