package com.bank.wealth.agent.session;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 会话库：把会话状态保存到执行记录所在的 SQLite 库，服务重启后恢复。
 * 状态整体存为一个 JSON 文本，增减字段时不需要改表结构；读取时字段缺失由 SessionState 自行忽略。
 */
public final class SessionPersistence {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Connection connection;
    private final Object lock = new Object();

    public SessionPersistence(String jdbcUrl) {
        try {
            Class.forName("org.sqlite.JDBC");
            connection = DriverManager.getConnection(jdbcUrl);
            try (Statement s = connection.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS session_state ("
                        + "session_id TEXT PRIMARY KEY, "
                        + "state TEXT NOT NULL, "
                        + "updated_at INTEGER NOT NULL)");
            }
        } catch (Exception e) {
            throw new IllegalStateException("会话库初始化失败: " + jdbcUrl, e);
        }
    }

    /** 读取会话状态；没有记录或内容无法解析时返回空。 */
    public Optional<SessionState> load(String sessionId) {
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT state FROM session_state WHERE session_id = ?")) {
                ps.setString(1, sessionId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.empty();
                    }
                    Map<String, Object> m = MAPPER.readValue(rs.getString(1), new TypeReference<Map<String, Object>>() {});
                    return Optional.of(SessionState.fromMap(sessionId, m));
                }
            } catch (Exception e) {
                return Optional.empty();
            }
        }
    }

    public void save(SessionState state) {
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement("INSERT OR REPLACE INTO session_state "
                    + "(session_id, state, updated_at) VALUES (?, ?, ?)")) {
                ps.setString(1, state.id());
                ps.setString(2, MAPPER.writeValueAsString(state.toMap()));
                ps.setLong(3, System.currentTimeMillis());
                ps.executeUpdate();
            } catch (Exception e) {
                throw new IllegalStateException("会话状态保存失败: " + state.id(), e);
            }
        }
    }

    public void delete(String sessionId) {
        synchronized (lock) {
            try (PreparedStatement ps = connection.prepareStatement("DELETE FROM session_state WHERE session_id = ?")) {
                ps.setString(1, sessionId);
                ps.executeUpdate();
            } catch (Exception e) {
                throw new IllegalStateException("会话状态删除失败: " + sessionId, e);
            }
        }
    }
}
