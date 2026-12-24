package com.tomato.tomato_backend.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class ConfiguredSupportLlmClientTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final SupportToolResult sampleToolResult = SupportToolResult.orderContext(new OrderSupportContext(
            UUID.randomUUID(), OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED,
            new OrderSupportContext.RestaurantInfo("Tomato", 15, "IN_PROGRESS_30_PERCENT"),
            null, null, null,
            new OrderSupportContext.OrderTimestamps(NOW.minusSeconds(600), NOW.minusSeconds(300), null, null, null, null),
            List.of(), NOW));

    @Test
    void returnsEmptyWithoutCallingHttpWhenProviderOrKeyNotConfigured() {
        HttpClient httpClient = mock(HttpClient.class);

        ConfiguredSupportLlmClient disabledProvider = new ConfiguredSupportLlmClient(
                props("none", "secret", "https://api.example.com", "gpt-test"), jsonMapper, httpClient);
        ConfiguredSupportLlmClient missingKey = new ConfiguredSupportLlmClient(
                props("openai", "", "https://api.example.com", "gpt-test"), jsonMapper, httpClient);
        ConfiguredSupportLlmClient missingUrl = new ConfiguredSupportLlmClient(
                props("openai", "secret", "", "gpt-test"), jsonMapper, httpClient);
        ConfiguredSupportLlmClient missingModel = new ConfiguredSupportLlmClient(
                props("openai", "secret", "https://api.example.com", " "), jsonMapper, httpClient);

        assertThat(disabledProvider.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();
        assertThat(missingKey.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();
        assertThat(missingUrl.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();
        assertThat(missingModel.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();
        verifyNoInteractions(httpClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void parsesStructuredIntentFromOpenAiCompatibleResponse() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("""
                {"choices":[{"message":{"content":"{\\"intent\\":\\"order_location\\"}"}}]}
                """);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        ConfiguredSupportLlmClient client = new ConfiguredSupportLlmClient(
                props("openai", "sk-test-secret", "https://api.example.com", "gpt-test"), jsonMapper, httpClient);

        Optional<SupportIntent> intent = client.classifyIntent("Where is my order?", sampleToolResult);

        assertThat(intent).contains(SupportIntent.ORDER_LOCATION);
        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(requestCaptor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(requestCaptor.getValue().uri()).isEqualTo(URI.create("https://api.example.com/v1/chat/completions"));
        assertThat(requestCaptor.getValue().headers().firstValue("Authorization")).contains("Bearer sk-test-secret");
    }

    @Test
    @SuppressWarnings("unchecked")
    void doesNotDuplicateV1OrChatCompletionsSuffixInEndpointUrl() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("""
                {"choices":[{"message":{"content":"{\\"intent\\":\\"RIDER_PICKUP\\"}"}}]}
                """);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        ConfiguredSupportLlmClient v1Client = new ConfiguredSupportLlmClient(
                props("openai", "sk-test-secret", "https://api.example.com/v1/", "gpt-test"), jsonMapper, httpClient);
        ConfiguredSupportLlmClient fullUrlClient = new ConfiguredSupportLlmClient(
                props("openai", "sk-test-secret", "https://api.example.com/custom/chat/completions", "gpt-test"),
                jsonMapper, httpClient);

        assertThat(v1Client.classifyIntent("Has my rider picked up?", sampleToolResult))
                .contains(SupportIntent.RIDER_PICKUP);
        assertThat(fullUrlClient.classifyIntent("Has my rider picked up?", sampleToolResult))
                .contains(SupportIntent.RIDER_PICKUP);

        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient, org.mockito.Mockito.times(2)).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(captor.getAllValues())
                .extracting(HttpRequest::uri)
                .containsExactly(
                        URI.create("https://api.example.com/v1/chat/completions"),
                        URI.create("https://api.example.com/custom/chat/completions"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void returnsEmptyOnHttpErrorsTimeoutAndMalformedPayloads() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> errorResponse = mock(HttpResponse.class);
        when(errorResponse.statusCode()).thenReturn(503);
        when(errorResponse.body()).thenReturn("service unavailable");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(errorResponse);

        ConfiguredSupportLlmClient client = new ConfiguredSupportLlmClient(
                props("openai", "sk-test-secret", "https://api.example.com/v1", "gpt-test"), jsonMapper, httpClient);
        assertThat(client.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();

        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new HttpTimeoutException("timed out"));
        assertThat(client.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();

        HttpResponse<String> invalidIntent = mock(HttpResponse.class);
        when(invalidIntent.statusCode()).thenReturn(200);
        when(invalidIntent.body()).thenReturn("""
                {"choices":[{"message":{"content":"{\\"intent\\":\\"INVENT_ORDER_FACT\\"}"}}]}
                """);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(invalidIntent);
        assertThat(client.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();

        HttpResponse<String> emptyChoices = mock(HttpResponse.class);
        when(emptyChoices.statusCode()).thenReturn(200);
        when(emptyChoices.body()).thenReturn("{\"choices\":[]}");
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(emptyChoices);
        assertThat(client.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void restoresInterruptStatusWhenInterrupted() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new InterruptedException("interrupted"));

        ConfiguredSupportLlmClient client = new ConfiguredSupportLlmClient(
                props("openai", "sk-test-secret", "https://api.example.com/v1", "gpt-test"), jsonMapper, httpClient);

        try {
            assertThat(client.classifyIntent("Where is my order?", sampleToolResult)).isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private AppProperties props(String provider, String apiKey, String baseUrl, String model) {
        return new AppProperties(
                null, null, null, null, null, null,
                new AppProperties.Support(provider, apiKey, baseUrl, model));
    }
}
