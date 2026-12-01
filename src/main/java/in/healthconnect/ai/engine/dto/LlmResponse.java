package in.healthconnect.ai.engine.dto;

import in.healthconnect.ai.conversation.dto.TokenUsage;

// The result of one LLM call: the reply text + how many tokens it used (for cost measurement).
public record LlmResponse(String reply, TokenUsage usage) {
}
