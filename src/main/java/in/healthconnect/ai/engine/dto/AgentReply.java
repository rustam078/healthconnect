package in.healthconnect.ai.engine.dto;

// What one agent turn returns to the client: the session id (so the client keeps the same conversation),
// the assistant's reply, and the total tokens that turn used (summed across every LLM call it made).
public record AgentReply(String sessionId, String reply,
                         Integer promptTokens, Integer completionTokens, Integer totalTokens) {
}
