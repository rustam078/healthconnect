package in.healthconnect.ai.conversation.dto;

import java.time.Instant;

// One row in the session list: enough to show and open a past chat.
public record ConversationSummary(Integer id, String sessionId, String name, String status, Instant updatedAt) {
}
