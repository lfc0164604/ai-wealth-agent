package com.bank.wealth.agent.api;

import com.bank.wealth.agent.config.AgentStack;
import com.bank.wealth.agent.orchestrator.Orchestrator;
import com.bank.wealth.agent.orchestrator.Orchestrator.Answer;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/** 问答接口：同步问答与流式问答共用同一编排器。 */
@RestController
@RequestMapping("/api")
public class ChatController {
    private final Orchestrator orchestrator;

    /** customerId：页面上选定的当前服务客户，可省略；问题里没有写客户编号时使用。 */
    public record ChatRequest(String sessionId, String question, String customerId) {}

    public ChatController(AgentStack stack) {
        this.orchestrator = stack.orchestrator();
    }

    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestBody ChatRequest req) {
        requireQuestion(req);
        return orchestrator.ask(req.sessionId(), req.question(), null, req.customerId()).toMap();
    }

    /** 事件顺序：delta（增量文本）-> answer（完整结果）；出参带 trace_id，可调用 /api/runs/{trace_id} 回放调用链。 */
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Map<String, Object>>> stream(@RequestBody ChatRequest req) {
        requireQuestion(req);
        return Flux.<ServerSentEvent<Map<String, Object>>>create(sink -> {
            try {
                Answer a = orchestrator.ask(req.sessionId(), req.question(),
                        delta -> sink.next(event("delta", Map.of("text", delta))), req.customerId());
                sink.next(event("answer", a.toMap()));
                sink.complete();
            } catch (RuntimeException e) {
                sink.next(event("error", Map.of("code", "INTERNAL_ERROR", "message", String.valueOf(e.getMessage()))));
                sink.complete();
            }
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /** 空白问题属于请求参数错误，返回 400，不进入编排流程。 */
    private static void requireQuestion(ChatRequest req) {
        if (req == null || req.question() == null || req.question().isBlank()) {
            throw new InvalidRequest("MISSING_QUESTION", "question 不能为空");
        }
    }

    public static final class InvalidRequest extends RuntimeException {
        public InvalidRequest(String code, String message) {
            super(message);
            this.code = code;
        }

        final String code;
    }

    @ExceptionHandler(InvalidRequest.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> invalid(InvalidRequest e) {
        return Map.of("error", e.code, "message", e.getMessage());
    }

    private static ServerSentEvent<Map<String, Object>> event(String name, Map<String, Object> data) {
        return ServerSentEvent.<Map<String, Object>>builder().event(name).data(data).build();
    }
}
