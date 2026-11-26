package in.healthconnect.ai.intent;

// What the classifier found: the chosen Intent plus the model's raw reply. We keep the raw text
// so that while learning/debugging we can see exactly what the model said before we mapped it.
public record IntentResult(Intent intent, String rawReply) {
}
