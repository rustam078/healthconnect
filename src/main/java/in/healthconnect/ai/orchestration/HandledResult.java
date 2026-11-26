package in.healthconnect.ai.orchestration;

// Result of handling one message: the RUN_ID (to trace/continue this turn), the intent, the status
// (AWAITING = the flow needs more input, else COMPLETED), and the reply/question to show the user.
public record HandledResult(Integer runId, String intent, String status, String reply) {
}
