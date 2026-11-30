package in.healthconnect.ai.intent.flow;

import java.util.List;

public record FlowDefinition(
        String intent,
        String name,
        Integer version,
        List<FlowStep> steps
) {
}