package com.tomato.tomato_backend.support;

/** The only choices an optional LLM is allowed to make; it never supplies order facts. */
public enum SupportIntent {
    ORDER_STATUS,
    ORDER_LOCATION,
    RIDER_PICKUP,
    DELAY_EXPLANATION
}
