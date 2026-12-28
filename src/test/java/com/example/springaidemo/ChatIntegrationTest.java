package com.example.springaidemo;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChatIntegrationTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final AtomicReference<String> received = new AtomicReference<>();
    private static HttpServer upstream;
    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort int port;

    @DynamicPropertySource
    static void configureModel(DynamicPropertyRegistry registry) throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/chat/completions", exchange -> {
            try (exchange) {
                var payload = JSON.readTree(exchange.getRequestBody());
                String question = payload.at("/messages/1/content").asString();
                received.set(question);
                boolean fail = "fail".equals(question);
                if (payload.path("stream").asBoolean(false)) {
                    respondStream(exchange, question, fail);
                    return;
                }
                String reply = fail ? "{\"error\":{\"message\":\"internal details\"}}" : """
                        {"id":"chatcmpl-demo","object":"chat.completion","created":1700000000,
                         "model":"deepseek-flash","choices":[{"index":0,"finish_reason":"stop",
                         "message":{"role":"assistant","content":"测试成功"}}]}
                        """;
                byte[] body = reply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(fail ? 401 : 200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        upstream.start();
        registry.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        registry.add("spring.ai.openai.api-key", () -> "local-test-only");
        registry.add("spring.ai.openai.chat.model", () -> "deepseek-flash");
    }

    private static void respondStream(com.sun.net.httpserver.HttpExchange exchange, String question, boolean fail)
            throws IOException {
        if (fail) {
            byte[] body = "{\"error\":{\"message\":\"internal details\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(401, body.length);
            exchange.getResponseBody().write(body);
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        if ("midfail".equals(question)) {
            // 先正常返回一段，再写入损坏的数据块，模拟生成中途上游异常。
            exchange.sendResponseHeaders(200, 0);
            var out = exchange.getResponseBody();
            out.write(("data: " + chunk("部分") + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.write("data: {not-json}\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            return;
        }
        String stream = "data: " + chunk("测试") + "\n\n"
                + "data: " + chunk("成功") + "\n\n"
                + "data: " + stopChunk() + "\n\n"
                + "data: [DONE]\n\n";
        byte[] body = stream.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private static String chunk(String content) {
        return "{\"id\":\"chatcmpl-demo\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                + "\"model\":\"deepseek-flash\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\",\"content\":\"" + content + "\"},\"finish_reason\":null}]}";
    }

    private static String stopChunk() {
        return "{\"id\":\"chatcmpl-demo\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,"
                + "\"model\":\"deepseek-flash\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}";
    }

    @AfterAll
    static void stopServer() {
        upstream.stop(0);
    }

    private HttpResponse<String> ask(String message) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(new ChatController.ChatRequest(message))))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> stream(String message) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat/stream"))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(new ChatController.ChatRequest(message))))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sendsLiteralUserMessageThroughSpringAi() throws Exception {
        var result = ask("请解释 {name}");
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(result.body()).get("answer").asString()).isEqualTo("测试成功");
        assertThat(received.get()).isEqualTo("请解释 {name}");
    }

    @Test
    void validatesInputBeforeCallingModel() throws Exception {
        assertThat(ask("  ").statusCode()).isEqualTo(400);
        assertThat(ask("x".repeat(4001)).statusCode()).isEqualTo(400);
    }

    @Test
    void hidesUpstreamErrors() throws Exception {
        var result = ask("fail");
        assertThat(result.statusCode()).isEqualTo(502);
        assertThat(result.body()).doesNotContain("internal details", "local-test-only");
    }

    @Test
    void streamsReplyAsServerSentEventsInOrder() throws Exception {
        var result = stream("请解释 {name}");
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        String body = result.body();
        assertThat(body).contains("event:delta")
                .contains("\"text\":\"测试\"")
                .contains("\"text\":\"成功\"")
                .contains("event:done")
                .doesNotContain("event:error");
        assertThat(body.indexOf("测试")).isLessThan(body.indexOf("成功"));
        assertThat(received.get()).isEqualTo("请解释 {name}");
    }

    @Test
    void streamRejectsInvalidInputWithJsonError() throws Exception {
        var result = stream("  ");
        assertThat(result.statusCode()).isEqualTo(400);
        assertThat(result.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(JSON.readTree(result.body()).get("error").asString()).contains("请输入");
    }

    @Test
    void streamReportsUpstreamFailureAsErrorEventWithoutLeakingDetails() throws Exception {
        var result = stream("fail");
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.body()).contains("event:error")
                .contains("调用模型失败")
                .doesNotContain("internal details", "local-test-only", "event:done");
    }

    @Test
    void streamKeepsPartialReplyWhenUpstreamFailsMidway() throws Exception {
        var result = stream("midfail");
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.body()).contains("\"text\":\"部分\"")
                .contains("event:error")
                .doesNotContain("not-json");
    }
}