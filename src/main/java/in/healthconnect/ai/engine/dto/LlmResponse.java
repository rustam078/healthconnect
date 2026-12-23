package in.healthconnect.ai.engine.dto;

import in.healthconnect.ai.conversation.dto.TokenUsage;

// The result of one LLM call: reply text + tokens used. ok=false jab model fail/unavailable ho - tab reply
// me ek user-friendly message hota hai (error-text nahi), taaki callers use parse na karein.
public record LlmResponse(String reply, TokenUsage usage, boolean ok) {

    // Successful reply (ok=true). Purane 2-arg callers aur test stubs isi se chalte hain.
    public LlmResponse(String reply, TokenUsage usage) {
        this(reply, usage, true);
    }

    // LLM fail/unavailable - reply me clean user-facing message, ok=false, zero tokens.
    public static LlmResponse failed(String userMessage) {
        return new LlmResponse(userMessage, TokenUsage.none(), false);
    }
}
