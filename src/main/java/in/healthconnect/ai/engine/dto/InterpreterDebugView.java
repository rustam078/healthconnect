package in.healthconnect.ai.engine.dto;

import in.healthconnect.ai.engine.interpreter.InterpretationAction;

import java.util.List;
import java.util.Map;

/**
 * Sanitized Phase 1 interpreter diagnostics returned alongside {@link AgentReply}
 * for the admin/test chat UI. Never includes stack traces or raw internal prompts.
 */
public record InterpreterDebugView(
        InterpretationAction action,
        String intent,
        Map<String, Object> extractedSlots,
        Map<String, Object> mentions,
        List<String> allowedIntents,
        List<SlotInfo> declaredSlots,
        String optionId,
        String validationStatus,
        String error
) {
    public record SlotInfo(String name, String valueType) {
    }
}
