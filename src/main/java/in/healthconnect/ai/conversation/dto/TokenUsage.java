package in.healthconnect.ai.conversation.dto;

// LLM token counts for one assistant turn (read from the model response). Null when a turn has no LLM
// call (user or tool messages). Kept per message so we can add up a conversation's total cost.
public record TokenUsage(Integer prompt, Integer completion, Integer total) {

    public static TokenUsage none() {
        return new TokenUsage(null, null, null);
    }
}
