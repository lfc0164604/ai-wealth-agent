package com.bank.wealth.mcp.audit;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 服务侧的工具调用留痕：每次调用记录工具名、入参、耗时、执行状态，供“检查工具调用是否多调/漏调”使用。
 */
public final class CallAuditLog {
    private final Connection connection;
    private final Object lock = new Object();

    public CallAuditLog(String jdbcUrl) {
        try {
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection(jdbcUrl);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS mcp_call_log (
                          id INTEGER PRIMARY KEY AUTOINCREMENT,
                          trace_id TEXT,
                          tool_name TEXT NOT NULL,
                          arguments TEXT,
                          status TEXT NOT NULL,
                          duration_ms INTEGER NOT NULL,
                          result_summary TEXT,
                          called_at TEXT NOT NULL
                        )""");
            }
        } catch (ClassNotFoundException | SQLException e) {
            throw new IllegalStateException("MCP 审计日志初始化失败: " + jdbcUrl, e);
        }
    }

    public void record(String traceId, String toolName, String arguments, String status, long durationMs,
            String resultSummary) {
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO mcp_call_log(trace_id, tool_name, arguments, status, duration_ms, result_summary, called_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
                ps.setString(1, traceId);
                ps.setString(2, toolName);
                ps.setString(3, cut(arguments, 4000));
                ps.setString(4, status);
                ps.setLong(5, durationMs);
                ps.setString(6, cut(resultSummary, 1000));
                ps.setString(7, Instant.now().toString());
                ps.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public List<Map<String, Object>> recent(int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT id, trace_id, tool_name, status, duration_ms, called_at FROM mcp_call_log ORDER BY id DESC LIMIT ?")) {
                ps.setInt(1, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", rs.getLong(1));
                        row.put("trace_id", rs.getString(2));
                        row.put("tool", rs.getString(3));
                        row.put("status", rs.getString(4));
                        row.put("duration_ms", rs.getLong(5));
                        row.put("called_at", rs.getString(6));
                        out.add(row);
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
