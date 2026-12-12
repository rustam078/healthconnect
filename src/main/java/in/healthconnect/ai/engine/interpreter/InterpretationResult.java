package in.healthconnect.ai.engine.interpreter;

import java.util.Map;

/**
 * Validated structured output of {@link MessageInterpreter}.
 * {@code extractedSlots} are committed COLLECT values; {@code mentions} are soft free-text the user
 * named for a SELECT slot (resolved to a real id later), kept separate so the two never mix.
 */
public record InterpretationResult(
        InterpretationAction action,
        String intent,
        String slot,
        String value,
        String optionId,
        Map<String, Object> extractedSlots,
        Map<String, Object> mentions
) {
    public InterpretationResult {
        extractedSlots = extractedSlots == null ? Map.of() : Map.copyOf(extractedSlots);
        mentions = mentions == null ? Map.of() : Map.copyOf(mentions);
    }

    // Back-compat constructor for the many callers that predate mentions (defaults to no mentions).
    public InterpretationResult(
            InterpretationAction action, String intent, String slot,
            String value, String optionId, Map<String, Object> extractedSlots
    ) {
        this(action, intent, slot, value, optionId, extractedSlots, Map.of());
    }

    public static InterpretationResult unknown() {
        return new InterpretationResult(InterpretationAction.UNKNOWN, null, null, null, null, Map.of(), Map.of());
    }
}
