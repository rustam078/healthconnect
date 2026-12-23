package in.healthconnect.ai.engine.dto;

import java.util.List;

// Ek agent turn ka scope: us intent ka instruction + sirf ye tools milein (null/empty = saare enabled) +
// handoffIntents (dusre intents jin pe agent kaam na kar sakne par switch kar sake; blank = koi nahi).
// instructions blank ho to AiAgentService generic/booking default use karta.
public record AgentScope(String instructions, List<String> allowedTools, String handoffIntents) {
}
