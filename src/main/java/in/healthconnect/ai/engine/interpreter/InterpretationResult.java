package in.healthconnect.ai.engine.interpreter;

import java.util.Map;

/**
 * Validated structured output of {@link MessageInterpreter}.
 * All six fields are always present in the JSON contract.
 */
public record InterpretationResult(
        InterpretationAction action,
        String intent,
        String slot,
        String value,
        String optionId,
        Map<String, Object> extractedSlots
) {
    public InterpretationResult {
        extractedSlots = extractedSlots == null ? Map.of() : Map.copyOf(extractedSlots);
    }

    public static InterpretationResult unknown() {
        return new InterpretationResult(InterpretationAction.UNKNOWN, null, null, null, null, Map.of());
    }
}
