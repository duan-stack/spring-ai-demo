package com.example.springaidemo;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api")
public class ChatController {
    private static final Logger log = LoggerFactory.getLogger(ChatController.class);
    private static final JsonMapper JSON = new JsonMapper();
    private static final MediaType EVENT_STREAM = new MediaType("text", "event-stream", StandardCharsets.UTF_8);
    private static final String INVALID_MESSAGE = "请输入 1 到 4000 个字符的有效问题。";
    private static final String MISSING_KEY = "请在启动应用前设置 AI_API_KEY，然后重启应用。";
    private static final String UPSTREAM_ERROR = "调用模型失败，请检查服务地址、模型名称、密钥和网络。";
    private final ChatClient client;
    private final ModelInfo info;

    public ChatController(ChatClient.Builder builder,
                          @Value("${spring.ai.openai.chat.model}") String model,
                          @Value("${spring.ai.openai.api-key}") String apiKey) {
        this.client = builder.defaultSystem("你是一位简明、实用的助手。默认用中文回答，代码示例请解释关键步骤。")
                .build();
        this.info = new ModelInfo(model, !apiKey.isBlank() && !"not-configured".equals(apiKey));
    }

    @GetMapping("/model")
    public ModelInfo model() {
        return info;
    }

    @PostMapping("/chat")
    public ResponseEntity<ChatReply> chat(@RequestBody ChatRequest request) {
        String message = request.message();
        if (message == null || message.isBlank() || message.length() > 4000) {
            return error(400, INVALID_MESSAGE);
        }
        if (!info.configured()) {
            return error(503, MISSING_KEY);
        }
        try {
            // 直接传入消息对象，让代码或 JSON 中的花括号保留原义。
            String answer = client.prompt().messages(new UserMessage(message.strip())).call().content();
            if (answer != null && !answer.isBlank()) {
                return ResponseEntity.ok(new ChatReply(answer, null));
            }
            return error(502, "模型未返回文本，请换个问题重试。");
        } catch (RuntimeException ex) {
            // 上游异常文本可能包含请求内容、凭据或地址，不直接返回给浏览器。
            log.warn("Model request failed: {}", ex.getClass().getSimpleName());
            return error(502, UPSTREAM_ERROR);
        }
    }

    /**
     * 流式问答，以 Server-Sent Events 逐步推送文本增量。
     * 事件：delta（data 为 {"text":"..."}）、done（正常结束）、error（生成中断，data 为 {"error":"..."}）。
     */
    @PostMapping("/chat/stream")
    public ResponseEntity<Flux<ServerSentEvent<String>>> chatStream(@RequestBody ChatRequest request) {
        String message = request.message();
        if (message == null || message.isBlank() || message.length() > 4000) {
            throw new ChatRequestException(HttpStatus.BAD_REQUEST, INVALID_MESSAGE);
        }
        if (!info.configured()) {
            throw new ChatRequestException(HttpStatus.SERVICE_UNAVAILABLE, MISSING_KEY);
        }
        Flux<ServerSentEvent<String>> events = client.prompt()
                .messages(new UserMessage(message.strip()))
                .stream()
                .content()
                .filter(delta -> delta != null && !delta.isEmpty())
                .map(delta -> sse("delta", Map.of("text", delta)))
                .concatWith(Flux.defer(() -> Flux.just(sse("done", Map.of()))))
                .onErrorResume(ex -> {
                    // 上游异常文本可能包含请求内容、凭据或地址，日志和事件都不透传。
                    log.warn("Streaming model request failed: {}", ex.getClass().getSimpleName());
                    return Flux.just(sse("error", Map.of("error", UPSTREAM_ERROR)));
                });
        return ResponseEntity.ok().contentType(EVENT_STREAM).body(events);
    }

    @ExceptionHandler(ChatRequestException.class)
    public ResponseEntity<ChatReply> handleRequestException(ChatRequestException ex) {
        return ResponseEntity.status(ex.status()).contentType(MediaType.APPLICATION_JSON)
                .body(new ChatReply(null, ex.getMessage()));
    }

    /** 把文本增量编码成单行 JSON，避免 SSE 的 data 行被换行拆断。 */
    private static ServerSentEvent<String> sse(String event, Map<String, String> payload) {
        return ServerSentEvent.<String>builder(JSON.writeValueAsString(payload)).event(event).build();
    }

    private static ResponseEntity<ChatReply> error(int status, String message) {
        return ResponseEntity.status(status).body(new ChatReply(null, message));
    }

    public record ModelInfo(String model, boolean configured) {}
    public record ChatRequest(String message) {}
    public record ChatReply(String answer, String error) {}

    static final class ChatRequestException extends RuntimeException {
        private final HttpStatus status;

        ChatRequestException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        HttpStatus status() {
            return status;
        }
    }
}