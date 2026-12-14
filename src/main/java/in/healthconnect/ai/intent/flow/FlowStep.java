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
        List<String> summary,

        // SELECT: option fields exposed for list detail and grounded entity Q&A (empty = none shared)
        List<String> infoFields,

        // SELECT: when no options are available — the message to show, and a step id to jump back to.
        String emptyMessage,
        String onEmptyGoTo,

        // COLLECT: optional prompt variants — one is picked at random each ask so it does not feel static.
        List<String> prompts
) {
    // Back-compat for callers/flows defined before infoFields existed.
    public FlowStep(
            String id, StepType type, String slot, ValueType valueType, Boolean required, String prompt,
            SelectMode mode, OptionsConfig options, RecommendationConfig recommendation, DisplayConfig display,
            String saveAs, FilterConfig filter, String childrenPath, String tool,
            Map<String, DataReference> inputs, Boolean requiresConfirmation, String message, List<String> summary
    ) {
        this(id, type, slot, valueType, required, prompt, mode, options, recommendation, display, saveAs, filter,
                childrenPath, tool, inputs, requiresConfirmation, message, summary, null, null, null, null);
    }

    // Back-compat for callers/flows defined before emptyMessage/onEmptyGoTo existed.
    public FlowStep(
            String id, StepType type, String slot, ValueType valueType, Boolean required, String prompt,
            SelectMode mode, OptionsConfig options, RecommendationConfig recommendation, DisplayConfig display,
            String saveAs, FilterConfig filter, String childrenPath, String tool,
            Map<String, DataReference> inputs, Boolean requiresConfirmation, String message, List<String> summary,
            List<String> infoFields
    ) {
        this(id, type, slot, valueType, required, prompt, mode, options, recommendation, display, saveAs, filter,
                childrenPath, tool, inputs, requiresConfirmation, message, summary, infoFields, null, null, null);
    }

    // Back-compat for callers/flows defined before prompts existed.
    public FlowStep(
            String id, StepType type, String slot, ValueType valueType, Boolean required, String prompt,
            SelectMode mode, OptionsConfig options, RecommendationConfig recommendation, DisplayConfig display,
            String saveAs, FilterConfig filter, String childrenPath, String tool,
            Map<String, DataReference> inputs, Boolean requiresConfirmation, String message, List<String> summary,
            List<String> infoFields, String emptyMessage, String onEmptyGoTo
    ) {
        this(id, type, slot, valueType, required, prompt, mode, options, recommendation, display, saveAs, filter,
                childrenPath, tool, inputs, requiresConfirmation, message, summary, infoFields, emptyMessage,
                onEmptyGoTo, null);
    }
}