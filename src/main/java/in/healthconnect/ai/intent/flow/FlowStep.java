package in.healthconnect.ai.intent.flow;

import java.util.List;
import java.util.Map;

public record FlowStep(
        String id,
        StepType type,

        // COLLECT
        String slot,
        ValueType valueType,
        Boolean required,
        String prompt,

        // SELECT
        SelectMode mode,
        OptionsConfig options,
        RecommendationConfig recommendation,
        DisplayConfig display,
        String saveAs,
        FilterConfig filter,
        String childrenPath,

        // TOOL
        String tool,
        Map<String, DataReference> inputs,
        Boolean requiresConfirmation,

        // CONFIRM / RESPOND
        String message,
        List<String> summary
) {
}