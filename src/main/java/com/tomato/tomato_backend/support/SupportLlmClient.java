package com.tomato.tomato_backend.support;

import java.util.Optional;

/**
 * Deliberately narrow LLM boundary. The model can select an answer intent from an immutable tool
 * result, but can neither invoke arbitrary tools nor generate/order authoritative facts.
 */
public interface SupportLlmClient {
    Optional<SupportIntent> classifyIntent(String question, SupportToolResult toolResult);
}
