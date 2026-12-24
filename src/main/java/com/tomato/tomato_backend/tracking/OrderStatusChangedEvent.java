package com.tomato.tomato_backend.tracking;

import java.time.Instant;
import java.util.UUID;

/** Published in the order transaction and consumed only after it commits. */
public record OrderStatusChangedEvent(UUID orderId, Instant occurredAt) {}
