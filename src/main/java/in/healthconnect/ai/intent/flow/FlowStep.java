package in.healthconnect.ai.intent.flow;

import in.healthconnect.ai.intent.flow.config.DisplayConfig;
import in.healthconnect.ai.intent.flow.config.FilterConfig;
import in.healthconnect.ai.intent.flow.config.ListSection;
import in.healthconnect.ai.intent.flow.config.OptionsConfig;
import in.healthconnect.ai.intent.flow.config.RecommendationConfig;
import in.healthconnect.ai.intent.flow.config.SelectMode;
import in.healthconnect.ai.intent.flow.value.DataReference;
import in.healthconnect.ai.intent.flow.value.ValueType;
import lombok.Builder;

import java.util.List;
import java.util.Map;

// Intent flow ka ek configured step. Flow JSON se field-naam ke hisaab se deserialize hota (Jackson), aur
// code me builder se banta - har step-type sirf apne zaroori fields set karta (lambi positional list nahi).
// Neeche fields step-type ke hisaab se grouped hain.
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

        // SELECT: option ke konse fields list-detail aur grounded Q&A ko dikhein (khaali = kuch nahi)
        List<String> infoFields,

        // SELECT: options na milne par - kya message dikhe, aur kis step id pe wapas jump ho
        String emptyMessage,
        String onEmptyGoTo,

        // COLLECT: alag-alag prompt variants - har baar ek random chunta taaki static na lage
        List<String> prompts,

        // LIST: ek page me kitne items (paginated list); null = default
        Integer pageSize,

        // RESPOND: prior step ke output OBJECT ko render karo - message me {field}, plus nested list sections
        // (jaise medicines, tests). fromStep = us step ka id jiska output dikhana hai.
        String fromStep,
        List<ListSection> sections
) {
}
