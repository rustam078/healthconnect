package in.healthconnect.ai.intent;

// What the classifier found: the chosen intent name (from the ai_intent table) plus the model's raw
// reply. We keep the raw text so that while learning/debugging we can see what the model said.
public record IntentResult(String intent, String rawReply) {
}
