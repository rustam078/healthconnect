package in.healthconnect.ai.orchestration;

// Result of handling one message: which intent (name) we routed to, and the reply we produced.
public record HandledResult(String intent, String reply) {
}
