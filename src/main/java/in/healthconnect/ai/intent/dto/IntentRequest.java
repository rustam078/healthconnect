package in.healthconnect.ai.intent.dto;

import in.healthconnect.ai.intent.entity.AgentMode;

public record IntentRequest(
        String name,
        String description,
        Boolean enabled,
        AgentMode mode,
        String agentTools,
        String agentPrompt
) {
}
