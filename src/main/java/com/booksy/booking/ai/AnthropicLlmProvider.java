package com.booksy.booking.ai;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Anthropic Messages API over plain HTTPS (no SDK). The key is the admin setting ai.anthropic_api_key
 * (write-only); without it {@link #configured()} is false and the receptionist is hidden. It is
 * never logged.
 */
@Component
@Slf4j
public class AnthropicLlmProvider implements LlmProvider {

    public static final String MODEL = "claude-sonnet-5-5";
    private static final URI ENDPOINT = URI.create("https://api.anthropic.com/v1/messages");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public AnthropicLlmProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override public String id() { return "anthropic"; }

    private String key() {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = 'ai.anthropic_api_key'", String.class);
            return v.isEmpty() || v.get(0) == null ? "" : v.get(0).trim();
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public boolean configured() {
        return !key().isBlank();
    }

    @Override
    public Turn complete(String system, List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
        String key = key();
        if (key.isBlank()) throw new LlmException("No API key");
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", MODEL);
            body.put("max_tokens", 700);
            body.put("system", system);
            body.put("tools", tools);
            body.put("messages", messages);
            HttpRequest req = HttpRequest.newBuilder(ENDPOINT)
                    .timeout(Duration.ofSeconds(30))
                    .header("content-type", "application/json")
                    .header("x-api-key", key)
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                log.warn("Anthropic answered {}", res.statusCode());
                throw new LlmException("Model answered " + res.statusCode());
            }
            return parse(mapper.readTree(res.body()));
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Anthropic call failed: {}", e.toString());
            throw new LlmException("Model unreachable");
        }
    }

    Turn parse(JsonNode root) {
        StringBuilder text = new StringBuilder();
        List<ToolCall> calls = new ArrayList<>();
        List<Map<String, Object>> content = new ArrayList<>();
        for (JsonNode block : root.path("content")) {
            String type = block.path("type").asText();
            if ("text".equals(type)) {
                text.append(block.path("text").asText());
                content.add(Map.of("type", "text", "text", block.path("text").asText()));
            } else if ("tool_use".equals(type)) {
                Map<String, Object> input = mapper.convertValue(block.path("input"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
                calls.add(new ToolCall(block.path("id").asText(), block.path("name").asText(), input));
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("type", "tool_use");
                b.put("id", block.path("id").asText());
                b.put("name", block.path("name").asText());
                b.put("input", input);
                content.add(b);
            }
        }
        return new Turn(text.toString().trim(), calls, content);
    }
}
