package in.healthconnect.ai.engine.dto;

import in.healthconnect.ai.conversation.entity.MessageRole;

// One past turn passed to the LLM as context (the recent-history window). Kept model-agnostic so the
// generic LlmService doesn't depend on the conversation entity.
public record ChatTurn(MessageRole role, String content) {
}
