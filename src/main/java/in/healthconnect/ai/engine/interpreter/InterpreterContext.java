package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.ValueType;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only snapshot of conversation and flow state passed to {@link MessageInterpreter}
 * and {@link InterpretationValidator}.
 * <p>
 * Separates {@code intentExtractableSlots} (patient-input {@code COLLECT} slots per enabled intent)
 * from {@code declaredSlots} (all active-flow state keys including {@code saveAs} outputs).
 */
public record InterpreterContext(
        String activeIntent,
        String currentStepId,
        StepType currentStepType,
        String expectedSlot,
        List<OptionItem> availableOptions,
        OptionItem pendingSuggestion,
        boolean confirmationPending,
        List<IntentInfo> allowedIntents,
        Set<String> declaredSlots,
        Map<String, List<SlotDefinition>> intentExtractableSlots,
        Map<String, Object> collectedSlots,
        List<ChatTurn> recentHistory,
        Map<String, List<SlotDefinition>> hintableSlots
) {
    public InterpreterContext {
        availableOptions = availableOptions == null ? List.of() : List.copyOf(availableOptions);
        allowedIntents = allowedIntents == null ? List.of() : List.copyOf(allowedIntents);
        declaredSlots = declaredSlots == null ? Set.of() : Set.copyOf(declaredSlots);
        intentExtractableSlots = copyIntentSlots(intentExtractableSlots);
        collectedSlots = copyNonNullEntries(collectedSlots);
        recentHistory = recentHistory == null ? List.of() : List.copyOf(recentHistory);
        hintableSlots = copyIntentSlots(hintableSlots);
    }

    // Back-compat constructor (pre-hintableSlots): defaults SELECT hint slots to none.
    public InterpreterContext(
            String activeIntent,
            String currentStepId,
            StepType currentStepType,
            String expectedSlot,
            List<OptionItem> availableOptions,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            List<IntentInfo> allowedIntents,
            Set<String> declaredSlots,
            Map<String, List<SlotDefinition>> intentExtractableSlots,
            Map<String, Object> collectedSlots,
            List<ChatTurn> recentHistory
    ) {
        this(
                activeIntent, currentStepId, currentStepType, expectedSlot, availableOptions,
                pendingSuggestion, confirmationPending, allowedIntents, declaredSlots,
                intentExtractableSlots, collectedSlots, recentHistory, Map.of()
        );
    }

    public InterpreterContext(
            String activeIntent,
            String currentStepId,
            StepType currentStepType,
            String expectedSlot,
            List<OptionItem> availableOptions,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            List<IntentInfo> allowedIntents,
            Set<String> declaredSlots,
            Map<String, Object> collectedSlots,
            List<ChatTurn> recentHistory
    ) {
        this(
                activeIntent,
                currentStepId,
                currentStepType,
                expectedSlot,
                availableOptions,
                pendingSuggestion,
                confirmationPending,
                allowedIntents,
                declaredSlots,
                Map.of(),
                collectedSlots,
                recentHistory
        );
    }

    public InterpreterContext(
            String activeIntent,
            String currentStepId,
            StepType currentStepType,
            String expectedSlot,
            List<OptionItem> availableOptions,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            List<IntentInfo> allowedIntents,
            Set<String> declaredSlots,
            List<ChatTurn> recentHistory
    ) {
        this(
                activeIntent,
                currentStepId,
                currentStepType,
                expectedSlot,
                availableOptions,
                pendingSuggestion,
                confirmationPending,
                allowedIntents,
                declaredSlots,
                Map.of(),
                Map.of(),
                recentHistory
        );
    }

    private static Map<String, List<SlotDefinition>> copyIntentSlots(Map<String, List<SlotDefinition>> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, List<SlotDefinition>> copy = new LinkedHashMap<>();
        source.forEach((intentName, slots) -> {
            if (intentName != null && !intentName.isBlank()) {
                copy.put(intentName, slots == null ? List.of() : List.copyOf(slots));
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Object> copyNonNullEntries(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) {
                copy.put(k, v);
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    // label is what the user sees (may be a display template); matchText is what a typed/hinted value is
    // matched against (the plain name), so a custom label template does not break option matching.
    public record OptionItem(String id, String label, Map<String, Object> info, String matchText) {
        public OptionItem {
            info = info == null ? Map.of() : info;
            matchText = (matchText == null || matchText.isBlank()) ? label : matchText;
        }

        public OptionItem(String id, String label) {
            this(id, label, Map.of(), label);
        }

        public OptionItem(String id, String label, Map<String, Object> info) {
            this(id, label, info, label);
        }
    }

    public record IntentInfo(String name, String description) {
    }

    public record SlotDefinition(String name, ValueType valueType) {
    }
}
