package in.healthconnect.ai.orchestration;

// One assistant turn's input: the user's message, and (optional) the runId to continue a paused flow.
// On a fresh conversation runId is null; to continue an AWAITING flow the client sends back its runId.
public record HandleRequest(String question, Integer runId) {
}
