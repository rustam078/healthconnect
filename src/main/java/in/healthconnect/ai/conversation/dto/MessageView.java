package in.healthconnect.ai.conversation.dto;

import java.time.Instant;

// One message shown in the chat (USER or ASSISTANT). Assistant turns carry the tokens they used so the
// loaded history shows the same token tag as a live reply.
public record MessageView(String role, String content, Integer promptTokens, Integer completionTokens,
                          Integer totalTokens, Instant createdAt) {
}
