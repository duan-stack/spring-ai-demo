package com.example.springaidemo;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.ai.openai.api-key=not-configured")
class NoKeyStartupTest {
    @LocalServerPort int port;

    @Test
    void servesHomepageAndExplainsMissingKey() throws Exception {
        var http = HttpClient.newHttpClient();
        var root = URI.create("http://127.0.0.1:" + port + "/");
        var page = http.send(HttpRequest.newBuilder(root).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("对话实验室");

        var model = http.send(HttpRequest.newBuilder(root.resolve("api/model")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(model.body()).contains("\"configured\":false").doesNotContain("not-configured");

        var request = HttpRequest.newBuilder(root.resolve("api/chat"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"hello\"}"))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("AI_API_KEY");

        var streamRequest = HttpRequest.newBuilder(root.resolve("api/chat/stream"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"hello\"}"))
                .build();
        var streamResponse = http.send(streamRequest, HttpResponse.BodyHandlers.ofString());
        assertThat(streamResponse.statusCode()).isEqualTo(503);
        assertThat(streamResponse.body()).contains("AI_API_KEY");
    }
}
