package com.tomato.tomato_backend.support;

/** Named, pre-authorized tool output supplied to the optional LLM intent classifier. */
public record SupportToolResult(String tool, OrderSupportContext result) {
    public static SupportToolResult orderContext(OrderSupportContext context) {
        return new SupportToolResult("get_order_context", context);
    }
}
