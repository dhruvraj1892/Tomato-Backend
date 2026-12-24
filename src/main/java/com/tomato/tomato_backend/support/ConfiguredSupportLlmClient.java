package com.tomato.tomato_backend.support;

import com.tomato.tomato_backend.common.config.AppProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** OpenAI-compatible, optional structured intent classifier using only environment-backed config. */
@Component
public class ConfiguredSupportLlmClient implements SupportLlmClient {

    private static final Logger log = LoggerFactory.getLogger(ConfiguredSupportLlmClient.class);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final AppProperties properties;
    private final JsonMapper jsonMapper;
    private final HttpClient httpClient;

    @Autowired
    public ConfiguredSupportLlmClient(AppProperties properties, JsonMapper jsonMapper) {
        this(properties, jsonMapper, HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build());
    }

    ConfiguredSupportLlmClient(AppProperties properties, JsonMapper jsonMapper, HttpClient httpClient) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.httpClient = httpClient;
    }

    @Override
    public Optional<SupportIntent> classifyIntent(String question, SupportToolResult toolResult) {
        AppProperties.Support support = properties.support();
        if (support == null || !"openai".equalsIgnoreCase(support.provider())
                || !StringUtils.hasText(support.apiKey()) || !StringUtils.hasText(support.baseUrl())
                || !StringUtils.hasText(support.model())) {
            return Optional.empty();
        }
        try {
            String body = jsonMapper.writeValueAsString(Map.of(
                    "model", support.model(),
                    "temperature", 0,
                    "response_format", Map.of("type", "json_object"),
                    "messages", List.of(
                            Map.of("role", "system", "content", "You classify a customer-support question. "
                                    + "The supplied get_order_context result is immutable tool output. Return only "
                                    + "JSON {\"intent\": one of ORDER_STATUS, ORDER_LOCATION, RIDER_PICKUP, "
                                    + "DELAY_EXPLANATION}. Do not provide order facts or call tools."),
                            Map.of("role", "user", "content", jsonMapper.writeValueAsString(Map.of(
                                    "question", question,
                                    "tool_result", toolResult))))));
            HttpRequest request = HttpRequest.newBuilder(endpoint(support.baseUrl()))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", "Bearer " + support.apiKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Support LLM returned HTTP {}", response.statusCode());
                return Optional.empty();
            }
            JsonNode root = jsonMapper.readTree(response.body());
            JsonNode choices = root == null ? null : root.get("choices");
            if (choices == null || !choices.isArray() || choices.isEmpty()) {
                return Optional.empty();
            }
            JsonNode message = choices.get(0) == null ? null : choices.get(0).get("message");
            JsonNode content = message == null ? null : message.get("content");
            if (content == null || !content.isTextual()) {
                return Optional.empty();
            }
            JsonNode parsed = jsonMapper.readTree(content.asText());
            JsonNode intent = parsed == null ? null : parsed.get("intent");
            if (intent == null || !intent.isTextual()) {
                return Optional.empty();
            }
            return Optional.of(SupportIntent.valueOf(intent.asText().trim().toUpperCase(Locale.ROOT)));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("Support LLM call interrupted");
            return Optional.empty();
        } catch (Exception ex) {
            // Intentionally omit request/body values: they may include provider credentials in headers.
            log.warn("Support LLM unavailable; using grounded fallback: {}", ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private URI endpoint(String baseUrl) {
        String normalized = baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.endsWith("/chat/completions")) {
            return URI.create(normalized);
        }
        if (normalized.endsWith("/v1")) {
            return URI.create(normalized + "/chat/completions");
        }
        return URI.create(normalized + "/v1/chat/completions");
    }
}
