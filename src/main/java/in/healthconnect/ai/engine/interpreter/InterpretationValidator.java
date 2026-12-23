package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.intent.flow.StepType;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Server-side guardrail that validates {@link InterpretationResult} against
 * {@link InterpreterContext} and downgrades invalid/unauthorized actions to {@link InterpretationAction#UNKNOWN}.
 */
@Component
public class InterpretationValidator {

    private static final String CATCH_ALL_INTENT = "GENERAL";

    public record ValidationOutcome(InterpretationResult result, boolean valid, String error) {
        static ValidationOutcome ok(InterpretationResult result) {
            return new ValidationOutcome(result, true, null);
        }

        static ValidationOutcome invalid(String error) {
            return new ValidationOutcome(InterpretationResult.unknown(), false, error);
        }
    }

    public InterpretationResult validate(InterpretationResult raw, InterpreterContext context) {
        return validateDetailed(raw, context).result();
    }

    // Thin dispatch: har action ka apna validator method (slot-filter + guards wahin). Pehle ye ek 140-line
    // switch tha.
    public ValidationOutcome validateDetailed(InterpretationResult raw, InterpreterContext context) {
        if (raw == null || raw.action() == null || context == null) {
            return ValidationOutcome.invalid("Missing interpretation result or context");
        }
        String activeIntent = blankToNull(context.activeIntent());
        return switch (raw.action()) {
            case START_INTENT -> validateStartIntent(raw, context);
            case SWITCH_INTENT -> validateSwitchIntent(raw, context);
            case PROVIDE_INPUT -> validateProvideInput(raw, context);
            case CHANGE_VALUE -> validateChangeValue(raw, context);
            case SELECT_OPTION -> validateSelectOption(raw, context);
            case ACCEPT_SUGGESTION, REJECT_SUGGESTION -> validateSuggestion(raw, context);
            case CONFIRM_ACTION, DECLINE_ACTION -> validateConfirmation(raw, context);
            case CANCEL_FLOW -> validateCancel(raw, context);
            case ASK_QUESTION -> ValidationOutcome.ok(
                    new InterpretationResult(raw.action(), activeIntent, null, null, null, Map.of()));
            case UNKNOWN -> ValidationOutcome.ok(InterpretationResult.unknown());
        };
    }

    private ValidationOutcome validateStartIntent(InterpretationResult raw, InterpreterContext context) {
        if (blankToNull(context.activeIntent()) != null) {
            return ValidationOutcome.invalid("Cannot start intent while a flow is already active");
        }
        String intent = blankToNull(raw.intent());
        String canonicalIntent = matchAllowedIntent(intent, context);
        if (canonicalIntent == null || !hasFlowOrIsGeneral(canonicalIntent, context)) {
            return ValidationOutcome.invalid("Unknown, disabled, or non-executable intent: " + safeLabel(intent));
        }
        Map<String, Object> filteredSlots = filterExtractedSlots(raw.extractedSlots(), collectSlotNamesForIntent(canonicalIntent, context));
        Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(canonicalIntent, context));
        return ValidationOutcome.ok(new InterpretationResult(
                raw.action(), canonicalIntent, null, null, null, filteredSlots, filteredMentions));
    }

    private ValidationOutcome validateSwitchIntent(InterpretationResult raw, InterpreterContext context) {
        String activeIntent = blankToNull(context.activeIntent());
        if (activeIntent == null) {
            return ValidationOutcome.invalid("Cannot switch intent when no flow is active");
        }
        String intent = blankToNull(raw.intent());
        String canonicalIntent = matchAllowedIntent(intent, context);
        if (canonicalIntent == null || !hasFlowOrIsGeneral(canonicalIntent, context)) {
            return ValidationOutcome.invalid("Unknown, disabled, or non-executable target intent: " + safeLabel(intent));
        }
        if (canonicalIntent.equalsIgnoreCase(activeIntent)) {
            return ValidationOutcome.invalid("Target intent matches the already active intent");
        }
        Map<String, Object> filteredSlots = filterExtractedSlots(raw.extractedSlots(), collectSlotNamesForIntent(canonicalIntent, context));
        Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(canonicalIntent, context));
        return ValidationOutcome.ok(new InterpretationResult(
                raw.action(), canonicalIntent, null, null, null, filteredSlots, filteredMentions));
    }

    private ValidationOutcome validateProvideInput(InterpretationResult raw, InterpreterContext context) {
        String activeIntent = blankToNull(context.activeIntent());
        String expectedSlot = blankToNull(context.expectedSlot());
        String slot = blankToNull(raw.slot());
        String value = blankToNull(raw.value());
        if (activeIntent == null
                || context.currentStepType() != StepType.COLLECT
                || expectedSlot == null
                || slot == null
                || !expectedSlot.equals(slot)
                || !isCollectSlot(expectedSlot, activeIntent, context)
                || value == null) {
            return ValidationOutcome.invalid(
                    "PROVIDE_INPUT requires a COLLECT step matching the expected slot and non-blank value");
        }
        Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
        Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
        return ValidationOutcome.ok(new InterpretationResult(
                raw.action(), activeIntent, expectedSlot, value, null, filteredSlots, filteredMentions));
    }

    private ValidationOutcome validateChangeValue(InterpretationResult raw, InterpreterContext context) {
        String activeIntent = blankToNull(context.activeIntent());
        String slot = blankToNull(raw.slot());
        String value = blankToNull(raw.value());
        // null value = "re-open this slot" (options/ask again). Slot pehle se set ho, YA abhi wala SELECT step ho
        // ("show me other doctors" doctor pick se pehle bhi chale).
        boolean targetsActiveSelect = context.currentStepType() == StepType.SELECT
                && slot != null && slot.equals(blankToNull(context.expectedSlot()));
        if (activeIntent == null
                || slot == null
                || !isChangeableSlot(slot, activeIntent, context)
                || (!context.collectedSlots().containsKey(slot) && !targetsActiveSelect)) {
            return ValidationOutcome.invalid("CHANGE_VALUE must target a previously set slot (COLLECT or SELECT)");
        }
        Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
        Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
        return ValidationOutcome.ok(new InterpretationResult(
                raw.action(), activeIntent, slot, value, null, filteredSlots, filteredMentions));
    }

    private ValidationOutcome validateSelectOption(InterpretationResult raw, InterpreterContext context) {
        if (context.currentStepType() != StepType.SELECT) {
            return ValidationOutcome.invalid("SELECT_OPTION is only allowed during a SELECT step");
        }
        String matchedOptionId = matchAvailableOption(blankToNull(raw.optionId()), context);
        if (matchedOptionId == null) {
            return ValidationOutcome.invalid("Selected optionId is not in available options");
        }
        String activeIntent = blankToNull(context.activeIntent());
        Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
        Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
        return ValidationOutcome.ok(new InterpretationResult(raw.action(), activeIntent,
                blankToNull(context.expectedSlot()), null, matchedOptionId, filteredSlots, filteredMentions));
    }

    private ValidationOutcome validateSuggestion(InterpretationResult raw, InterpreterContext context) {
        OptionItem pending = context.pendingSuggestion();
        String serverSuggestionId = pending == null ? null : blankToNull(pending.id());
        if (serverSuggestionId == null) {
            return ValidationOutcome.invalid("No pending suggestion exists to accept or reject");
        }
        // Accept/reject ke saath name kiye values rakhte hain (COLLECT value -> slot, SELECT value -> hint).
        String activeIntent = blankToNull(context.activeIntent());
        Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
        Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
        return ValidationOutcome.ok(new InterpretationResult(raw.action(), activeIntent,
                blankToNull(context.expectedSlot()), null, serverSuggestionId, filteredSlots, filteredMentions));
    }

    private ValidationOutcome validateConfirmation(InterpretationResult raw, InterpreterContext context) {
        if (context.currentStepType() != StepType.CONFIRM || !context.confirmationPending()) {
            return ValidationOutcome.invalid("Confirmation action requires a pending CONFIRM step");
        }
        return ValidationOutcome.ok(new InterpretationResult(
                raw.action(), blankToNull(context.activeIntent()), null, null, null, Map.of()));
    }

    private ValidationOutcome validateCancel(InterpretationResult raw, InterpreterContext context) {
        String activeIntent = blankToNull(context.activeIntent());
        if (activeIntent == null) {
            return ValidationOutcome.invalid("Cannot cancel flow when no flow is active");
        }
        return ValidationOutcome.ok(new InterpretationResult(raw.action(), activeIntent, null, null, null, Map.of()));
    }

    private boolean hasFlowOrIsGeneral(String canonicalIntent, InterpreterContext context) {
        if (CATCH_ALL_INTENT.equalsIgnoreCase(canonicalIntent)) {
            return true;
        }
        return context.intentExtractableSlots() != null && context.intentExtractableSlots().containsKey(canonicalIntent);
    }

    private Set<String> collectSlotNamesForIntent(String canonicalIntent, InterpreterContext context) {
        return slotNames(context == null ? null : context.intentExtractableSlots(), canonicalIntent);
    }

    // SELECT hint slot names declared for an intent — the only keys a "mentions" value may use.
    private Set<String> hintSlotNamesForIntent(String canonicalIntent, InterpreterContext context) {
        return slotNames(context == null ? null : context.hintableSlots(), canonicalIntent);
    }

    private static Set<String> slotNames(Map<String, List<SlotDefinition>> slotsByIntent, String canonicalIntent) {
        if (canonicalIntent == null || slotsByIntent == null) {
            return Set.of();
        }
        List<SlotDefinition> defs = slotsByIntent.get(canonicalIntent);
        if (defs == null || defs.isEmpty()) {
            return Set.of();
        }
        return defs.stream()
                .map(SlotDefinition::name)
                .filter(name -> name != null && !name.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    private Map<String, Object> filterActiveFlowExtractedSlots(
            Map<String, Object> extracted,
            String activeIntent,
            InterpreterContext context
    ) {
        if (activeIntent != null && context.intentExtractableSlots().containsKey(activeIntent)) {
            return filterExtractedSlots(extracted, collectSlotNamesForIntent(activeIntent, context));
        }
        return filterExtractedSlots(extracted, context.declaredSlots());
    }

    private String matchAllowedIntent(String intent, InterpreterContext context) {
        if (intent == null) {
            return null;
        }
        for (IntentInfo allowed : context.allowedIntents()) {
            if (allowed.name() != null && allowed.name().equalsIgnoreCase(intent)) {
                return allowed.name();
            }
        }
        return null;
    }

    private String matchAvailableOption(String optionId, InterpreterContext context) {
        if (optionId == null) {
            return null;
        }
        String trimmed = optionId.trim();
        List<OptionItem> options = context.availableOptions();
        if (options == null) {
            return null;
        }
        for (OptionItem option : options) {
            if (option.id() != null && option.id().equals(trimmed)) {
                return option.id();
            }
        }
        // A lone display letter (A, B, C ...) selects by position, matching how options are listed to the user.
        if (trimmed.length() == 1 && Character.isLetter(trimmed.charAt(0))) {
            int index = Character.toUpperCase(trimmed.charAt(0)) - 'A';
            if (index >= 0 && index < options.size()) {
                return options.get(index).id();
            }
        }
        // Not an exact id or letter: pass the user's reference through so the step executor can resolve it
        // deterministically (e.g. "2pm" -> "14:00" via the option matcher) or re-prompt if truly unknown.
        return trimmed.isEmpty() ? null : trimmed;
    }

    private boolean isDeclaredSlot(String slot, Set<String> declaredSlots) {
        return slot != null && declaredSlots != null && !declaredSlots.isEmpty() && declaredSlots.contains(slot);
    }

    private boolean isCollectSlot(String slot, String activeIntent, InterpreterContext context) {
        if (!isDeclaredSlot(slot, context.declaredSlots())) {
            return false;
        }
        if (activeIntent != null && context.intentExtractableSlots().containsKey(activeIntent)) {
            return collectSlotNamesForIntent(activeIntent, context).contains(slot);
        }
        return true;
    }

    // A slot the user may revise: a COLLECT input, or a SELECT (hint) slot they already chose.
    private boolean isChangeableSlot(String slot, String activeIntent, InterpreterContext context) {
        return isCollectSlot(slot, activeIntent, context)
                || hintSlotNamesForIntent(activeIntent, context).contains(slot);
    }

    private Map<String, Object> filterExtractedSlots(Map<String, Object> extracted, Set<String> allowedSlots) {
        if (extracted == null || extracted.isEmpty() || allowedSlots == null || allowedSlots.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> filtered = extracted.entrySet().stream()
                .filter(e -> e.getKey() != null
                        && allowedSlots.contains(e.getKey())
                        && e.getValue() != null
                        && !(e.getValue() instanceof String s && s.isBlank()))
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (a, b) -> b,
                        LinkedHashMap::new
                ));
        return filtered.isEmpty() ? Map.of() : Collections.unmodifiableMap(filtered);
    }

    private String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private String safeLabel(String value) {
        return value == null ? "null" : value;
    }
}
