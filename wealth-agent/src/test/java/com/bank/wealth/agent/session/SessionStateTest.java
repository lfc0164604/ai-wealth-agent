package com.bank.wealth.agent.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 会话状态：超出保留范围的轮次进入待摘要列表，摘要写入后清除；序列化后能够原样恢复。 */
class SessionStateTest {

    @Test
    void keepsSixRecentTurnsAndQueuesOlderOnes() {
        SessionState s = new SessionState("s1");
        for (int i = 1; i <= SessionState.RECENT_TURNS; i++) {
            s.addTurn("问" + i, "答" + i);
        }
        assertTrue(s.pendingSummary().isEmpty());
        s.addTurn("问7", "答7");
        assertEquals(List.of("问1"), s.pendingSummary().stream().map(t -> t[0]).toList());
        assertEquals(SessionState.RECENT_TURNS, s.recentTurns(10).size());
        assertEquals("问2", s.recentTurns(10).getFirst()[0]);
    }

    @Test
    void summaryReplacesOnlyTheSummarizedTurns() {
        SessionState s = new SessionState("s1");
        for (int i = 1; i <= 9; i++) {
            s.addTurn("问" + i, "答" + i);
        }
        List<String[]> first = s.pendingSummary();
        assertEquals(3, first.size());
        s.addTurn("问10", "答10");
        s.applySummary("摘要A", first);
        assertEquals("摘要A", s.summary());
        // 第 10 轮在生成摘要期间掉出，仍留在待摘要列表里
        assertEquals(List.of("问4"), s.pendingSummary().stream().map(t -> t[0]).toList());
    }

    @Test
    void survivesSerializeAndRestore() {
        SessionState s = new SessionState("s-1");
        s.putSlot("amount_wan", "30");
        s.setLastCustomerId("test-r2-01");
        s.setLastProducts(List.of("产品A", "产品B"));
        s.setLastIntent("PRODUCT_FEE", "PRODUCT");
        for (int i = 1; i <= 8; i++) {
            s.addTurn("问" + i, "答" + i);
        }
        s.applySummary("客户关注费率", s.pendingSummary());
        s.addTurn("问9", "答9");

        Map<String, Object> json = new com.fasterxml.jackson.databind.ObjectMapper().convertValue(s.toMap(), Map.class);
        SessionState r = SessionState.fromMap("s-1", json);

        assertEquals("30", r.slot("amount_wan"));
        assertEquals("test-r2-01", r.lastCustomerId());
        assertEquals(List.of("产品A", "产品B"), r.lastProducts());
        assertEquals("PRODUCT_FEE", r.lastIntentCode());
        assertEquals("客户关注费率", r.summary());
        assertEquals(SessionState.RECENT_TURNS, r.recentTurns(10).size());
        assertEquals(List.of("问3"), r.pendingSummary().stream().map(t -> t[0]).toList());
        assertFalse(r.expired(60_000));
    }

    @Test
    void restoreIgnoresMissingOrMalformedFields() {
        SessionState r = SessionState.fromMap("s-2", Map.of("history", List.of(List.of("只有一问")), "summary", "x"));
        assertNull(r.lastIntentCode());
        assertTrue(r.recentTurns(5).isEmpty());
        assertEquals("x", r.summary());
        assertTrue(SessionState.fromMap("s-3", null).pendingSummary().isEmpty());
    }
}
