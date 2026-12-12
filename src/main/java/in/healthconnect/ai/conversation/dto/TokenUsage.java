package in.healthconnect.ai.conversation.dto;

// LLM token counts for one assistant turn (read from the model response). Null when a turn has no LLM
// call (user or tool messages). Kept per message so we can add up a conversation's total cost.
public record TokenUsage(Integer prompt, Integer completion, Integer total) {

    public static TokenUsage none() {
        return new TokenUsage(null, null, null);
    }

    public TokenUsage plus(TokenUsage other) {
        if (other == null || other.isEmpty()) {
            return this;
        }
        if (this.isEmpty()) {
            return other;
        }
        int p = (prompt == null ? 0 : prompt) + (other.prompt == null ? 0 : other.prompt);
        int c = (completion == null ? 0 : completion) + (other.completion == null ? 0 : other.completion);
        int t = (total == null ? 0 : total) + (other.total == null ? 0 : other.total);
        return new TokenUsage(p, c, t);
    }

    private boolean isEmpty() {
        return prompt == null && completion == null && total == null;
    }
}
