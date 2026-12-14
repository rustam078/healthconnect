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

    public ValidationOutcome validateDetailed(InterpretationResult raw, InterpreterContext context) {
        if (raw == null || raw.action() == null || context == null) {
            return ValidationOutcome.invalid("Missing interpretation result or context");
        }

        InterpretationAction action = raw.action();
        String activeIntent = blankToNull(context.activeIntent());
        String intent = blankToNull(raw.intent());
        String slot = blankToNull(raw.slot());
        String value = blankToNull(raw.value());
        String optionId = blankToNull(raw.optionId());

        return switch (action) {
            case START_INTENT -> {
                if (activeIntent != null) {
                    yield ValidationOutcome.invalid("Cannot start intent while a flow is already active");
                }
                String canonicalIntent = matchAllowedIntent(intent, context);
                if (canonicalIntent == null || !hasFlowOrIsGeneral(canonicalIntent, context)) {
                    yield ValidationOutcome.invalid("Unknown, disabled, or non-executable intent: " + safeLabel(intent));
                }
                Set<String> targetCollectSlots = collectSlotNamesForIntent(canonicalIntent, context);
                Map<String, Object> filteredSlots = filterExtractedSlots(raw.extractedSlots(), targetCollectSlots);
                Map<String, Object> filteredMentions = filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(canonicalIntent, context));
                yield ValidationOutcome.ok(new InterpretationResult(
                        action, canonicalIntent, null, null, null, filteredSlots, filteredMentions));
            }
            case SWITCH_INTENT -> {
                if (activeIntent == null) {
                    yield ValidationOutcome.invalid("Cannot switch intent when no flow is active");
                }
                String canonicalIntent = matchAllowedIntent(intent, context);
                if (canonicalIntent == null || !hasFlowOrIsGeneral(canonicalIntent, context)) {
                    yield ValidationOutcome.invalid("Unknown, disabled, or non-executable target intent: " + safeLabel(intent));
                }
                if (canonicalIntent.equalsIgnoreCase(activeIntent)) {
                    yield ValidationOutcome.invalid("Target intent matches the already active intent");
                }
                Set<String> targetCollectSlots = collectSlotNamesForIntent(canonicalIntent, context);
                Map<String, Object> filteredSlots = filterExtractedSlots(raw.extractedSlots(), targetCollectSlots);
                Map<String, Object> filteredMentions =
                        filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(canonicalIntent, context));
                yield ValidationOutcome.ok(new InterpretationResult(
                        action, canonicalIntent, null, null, null, filteredSlots, filteredMentions));
            }
            case PROVIDE_INPUT -> {
                String expectedSlot = blankToNull(context.expectedSlot());
                if (activeIntent == null
                        || context.currentStepType() != StepType.COLLECT
                        || expectedSlot == null
                        || slot == null
                        || !expectedSlot.equals(slot)
                        || !isCollectSlot(expectedSlot, activeIntent, context)
                        || value == null) {
                    yield ValidationOutcome.invalid(
                            "PROVIDE_INPUT requires a COLLECT step matching the expected slot and non-blank value");
                }
                Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
                Map<String, Object> filteredMentions =
                        filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
                yield ValidationOutcome.ok(new InterpretationResult(
                        action, activeIntent, expectedSlot, value, null, filteredSlots, filteredMentions));
            }
            case CHANGE_VALUE -> {
                // A null value is allowed: it means "re-open this slot" (show the options / ask again).
                // The slot must already be set, OR be the SELECT step we are on now — so "show me other
                // doctors" / "change the doctor" works even before a doctor has been picked.
                boolean targetsActiveSelect = context.currentStepType() == StepType.SELECT
                        && slot != null && slot.equals(blankToNull(context.expectedSlot()));
                if (activeIntent == null
                        || slot == null
                        || !isChangeableSlot(slot, activeIntent, context)
                        || (!context.collectedSlots().containsKey(slot) && !targetsActiveSelect)) {
                    yield ValidationOutcome.invalid(
                            "CHANGE_VALUE must target a previously set slot (COLLECT or SELECT)");
                }
                Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
                Map<String, Object> filteredMentions =
                        filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
                yield ValidationOutcome.ok(new InterpretationResult(
                        action, activeIntent, slot, value, null, filteredSlots, filteredMentions));
            }
            case SELECT_OPTION -> {
                if (context.currentStepType() != StepType.SELECT) {
                    yield ValidationOutcome.invalid("SELECT_OPTION is only allowed during a SELECT step");
                }
                String matchedOptionId = matchAvailableOption(optionId, context);
                if (matchedOptionId == null) {
                    yield ValidationOutcome.invalid("Selected optionId is not in available options");
                }
                Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
                Map<String, Object> filteredMentions =
                        filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
                yield ValidationOutcome.ok(new InterpretationResult(
                        action,
                        activeIntent,
                        blankToNull(context.expectedSlot()),
                        null,
                        matchedOptionId,
                        filteredSlots,
                        filteredMentions
                ));
            }
            case ACCEPT_SUGGESTION, REJECT_SUGGESTION -> {
                OptionItem pending = context.pendingSuggestion();
                String serverSuggestionId = pending == null ? null : blankToNull(pending.id());
                if (serverSuggestionId == null) {
                    yield ValidationOutcome.invalid("No pending suggestion exists to accept or reject");
                }
                // Values named alongside the accept/reject (e.g. "ok, book it for tomorrow at 10am") are
                // kept: a COLLECT value (date) as an extracted slot, a SELECT value (time) as a hint.
                Map<String, Object> filteredSlots = filterActiveFlowExtractedSlots(raw.extractedSlots(), activeIntent, context);
                Map<String, Object> filteredMentions =
                        filterExtractedSlots(raw.mentions(), hintSlotNamesForIntent(activeIntent, context));
                yield ValidationOutcome.ok(new InterpretationResult(
                        action,
                        activeIntent,
                        blankToNull(context.expectedSlot()),
                        null,
                        serverSuggestionId,
                        filteredSlots,
                        filteredMentions
                ));
            }
            case CONFIRM_ACTION, DECLINE_ACTION -> {
                if (context.currentStepType() != StepType.CONFIRM || !context.confirmationPending()) {
                    yield ValidationOutcome.invalid("Confirmation action requires a pending CONFIRM step");
                }
                yield ValidationOutcome.ok(new InterpretationResult(action, activeIntent, null, null, null, Map.of()));
            }
            case ASK_QUESTION -> ValidationOutcome.ok(
                    new InterpretationResult(action, activeIntent, null, null, null, Map.of()));
            case CANCEL_FLOW -> {
                if (activeIntent == null) {
                    yield ValidationOutcome.invalid("Cannot cancel flow when no flow is active");
                }
                yield ValidationOutcome.ok(new InterpretationResult(action, activeIntent, null, null, null, Map.of()));
            }
            case UNKNOWN -> ValidationOutcome.ok(InterpretationResult.unknown());
        };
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
