package in.healthconnect.ai.orchestration;

// One assistant turn's input: just the user's message. The conversation it belongs to comes from the
// X-Ai-Session-Id header (one row per session), so the client no longer tracks a runId.
public record HandleRequest(String question) {
}
