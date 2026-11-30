package in.healthconnect.ai.flow;

import java.util.Map;

// Small pure helpers over a flow's steps + the run's slots: the slot/output key a step owns, finding a
// step by that key, and clearing a slot plus everything downstream of it. Pure (no Spring/DB) so a
// revision ("change the doctor") can be reasoned about and unit-tested on its own.
public final class FlowSlots {

    private FlowSlots() {
    }

    // The slot/output key a step reads or writes in the slots map.
    public static String keyOf(FlowStep step) {
        return switch (step.type()) {
            case "TOOL" -> step.saveAs() != null ? step.saveAs() : step.tool();
            case "CONFIRM" -> "__confirmed";
            case "SAY" -> "__reply";
            default -> step.slot();
        };
    }

    // The nearest user-collected step (ASK/SUGGEST/CHOOSE) BEFORE `before`, or -1. Used to re-ask the
    // upstream slot (e.g. date) when a later step's options come back empty.
    public static int previousSlotStepIndex(FlowStep[] steps, int before) {
        for (int i = Math.min(before, steps.length) - 1; i >= 0; i--) {
            if (isSlotStep(steps[i])) {
                return i;
            }
        }
        return -1;
    }

    // A step the user answers (vs. a TOOL/CONFIRM/SAY the engine runs).
    public static boolean isSlotStep(FlowStep step) {
        return "ASK".equals(step.type()) || "SUGGEST".equals(step.type()) || "CHOOSE".equals(step.type());
    }

    // Index of the step that owns `key` (first match), or -1. Used to find a revision's target step.
    public static int indexOfStepKey(FlowStep[] steps, String key) {
        if (key == null) {
            return -1;
        }
        for (int i = 0; i < steps.length; i++) {
            if (key.equals(keyOf(steps[i]))) {
                return i;
            }
        }
        return -1;
    }

    // Clear every slot produced from `fromIndex` onward (the target slot + its downstream), including a
    // CHOOSE step's label/pick and a SUGGEST's "suggested" - so a revision re-collects a clean subtree.
    public static void clearFrom(FlowStep[] steps, Map<String, Object> slots, int fromIndex) {
        for (int i = Math.max(fromIndex, 0); i < steps.length; i++) {
            FlowStep step = steps[i];
            removeKey(slots, keyOf(step));
            if ("CHOOSE".equals(step.type())) {
                removeKey(slots, step.labelInto());
                removeKey(slots, step.pickInto());
            }
            if ("SUGGEST".equals(step.type())) {
                removeKey(slots, "suggested");
            }
        }
    }

    // Remove a slot and its recorded source/error, so a cleared step shows PENDING again.
    private static void removeKey(Map<String, Object> slots, String key) {
        if (key == null) {
            return;
        }
        slots.remove(key);
        stripFromSub(slots, "__sources", key);
        stripFromSub(slots, "__errors", key);
    }

    @SuppressWarnings("unchecked")
    private static void stripFromSub(Map<String, Object> slots, String sub, String key) {
        if (slots.get(sub) instanceof Map<?, ?> map) {
            ((Map<String, Object>) map).remove(key);
        }
    }
}
