package in.healthconnect.ai.intent.flow;

import lombok.Builder;

import java.util.List;
import java.util.Map;

// One configured step of an intent flow. Deserialized from the flow JSON by field name (Jackson), and
// built programmatically via the generated builder — so callers set only the fields a step type needs
// (no long positional argument lists).
@Builder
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
        List<String> prompts,

        // LIST: how many items to show per page (deterministic paginated list); null falls back to a default.
        Integer pageSize,

        // RESPOND: render a prior step's output OBJECT - {field} in message from that object, plus nested
        // list sections (e.g. medicines, tests). fromStep = us step ka id jiska output render karna hai.
        String fromStep,
        List<ListSection> sections
) {
}
