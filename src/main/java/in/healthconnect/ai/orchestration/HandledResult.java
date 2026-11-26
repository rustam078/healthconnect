package in.healthconnect.ai.orchestration;

// Result of handling one message: the RUN_ID (to trace this turn in the audit tables), the intent
// (name) we routed to, and the reply we produced.
public record HandledResult(Integer runId, String intent, String reply) {
}
