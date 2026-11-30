package in.healthconnect.ai.flow.model;

import java.util.List;

public record FlowDefinition(
        String intent,
        String name,
        Integer version,
        List<FlowStep> steps
) {
}