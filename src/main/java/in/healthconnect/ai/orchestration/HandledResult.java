package in.healthconnect.ai.orchestration;

import in.healthconnect.ai.intent.Intent;

// Result of handling one message: which intent we routed to, and the reply we produced.
public record HandledResult(Intent intent, String reply) {
}
