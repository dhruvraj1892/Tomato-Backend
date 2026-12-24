package com.tomato.tomato_backend.tracking;

import java.time.Instant;
import java.util.UUID;

/** Published in the dispatch transaction and consumed only after it commits. */
public record OrderRiderAssignedEvent(UUID orderId, UUID riderId, Instant occurredAt) {}
