package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.FlowExecutionView.ToolExecutionSummary;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.intent.flow.DataReference;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.ValueSource;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Execution context passed to {@link FlowStepExecutor} implementations during a single turn.
 * Contains only the active flow state and current interpretation, never full chat transcripts.
 */
@Getter
@Setter
public class FlowExecutionContext {

    private final Integer conversationId;
    private final String userRef;
    private final String activeIntent;
    private final FlowDefinition flowDefinition;
    private final Map<String, Object> collectedSlots;
    private final Map<String, Object> stepOutputs;
    private final Map<String, Object> hints;
    private final List<ToolExecutionSummary> toolExecutions = new ArrayList<>();

    private String currentStepId;
    // Per-turn note: the stated value the current options were narrowed by (e.g. a time), for clearer prompts.
    private String availabilityNote;
    private List<OptionItem> availableOptions;
    private OptionItem selectedOption;
    private OptionItem pendingSuggestion;
    private boolean confirmationPending;
    private Map<String, Object> pendingConfirmation;
    private boolean confirmationGrantedForTurn;
    private boolean suggestionRejectedForTurn;
    private InterpretationResult interpretation;
    private String rawUserMessage;
    private TokenUsage accumulatedTokenUsage = TokenUsage.none();

    public FlowExecutionContext(
            Integer conversationId,
            String userRef,
            String activeIntent,
            FlowDefinition flowDefinition,
            String currentStepId,
            Map<String, Object> collectedSlots,
            Map<String, Object> stepOutputs,
            List<OptionItem> availableOptions,
            OptionItem selectedOption,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            Map<String, Object> pendingConfirmation,
            InterpretationResult interpretation,
            String rawUserMessage
    ) {
        this(conversationId, userRef, activeIntent, flowDefinition, currentStepId, collectedSlots, stepOutputs,
                availableOptions, selectedOption, pendingSuggestion, confirmationPending, pendingConfirmation,
                interpretation, rawUserMessage, Map.of());
    }

    public FlowExecutionContext(
            Integer conversationId,
            String userRef,
            String activeIntent,
            FlowDefinition flowDefinition,
            String currentStepId,
            Map<String, Object> collectedSlots,
            Map<String, Object> stepOutputs,
            List<OptionItem> availableOptions,
            OptionItem selectedOption,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            Map<String, Object> pendingConfirmation,
            InterpretationResult interpretation,
            String rawUserMessage,
            Map<String, Object> hints
    ) {
        this.conversationId = conversationId;
        this.userRef = userRef;
        this.activeIntent = activeIntent;
        this.flowDefinition = flowDefinition;
        this.currentStepId = currentStepId;
        this.collectedSlots = collectedSlots == null ? new LinkedHashMap<>() : new LinkedHashMap<>(collectedSlots);
        this.stepOutputs = stepOutputs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(stepOutputs);
        this.hints = hints == null ? new LinkedHashMap<>() : new LinkedHashMap<>(hints);
        this.availableOptions = availableOptions == null ? List.of() : new ArrayList<>(availableOptions);
        this.selectedOption = selectedOption;
        this.pendingSuggestion = pendingSuggestion;
        this.confirmationPending = confirmationPending;
        this.pendingConfirmation = pendingConfirmation == null ? Map.of() : new LinkedHashMap<>(pendingConfirmation);
        this.interpretation = interpretation;
        this.rawUserMessage = rawUserMessage;
    }

    // Read and remove a one-shot hint for a SELECT slot (used once at its step, then dropped).
    public Object consumeHint(String slot) {
        return slot == null ? null : hints.remove(slot);
    }

    // Read a hint without removing it, so an unmet preference can survive for a later retry.
    public Object peekHint(String slot) {
        return slot == null ? null : hints.get(slot);
    }

    /** Reserved prefix under which a SELECT step's chosen display label is kept beside its id value. */
    public static final String SELECTION_LABEL_PREFIX = "__label__";

    // Remember the human-friendly label a SELECT step chose, so a later summary can show it instead of the id.
    public void putSelectionLabel(String slot, String label) {
        if (slot != null && !slot.isBlank() && label != null) {
            collectedSlots.put(SELECTION_LABEL_PREFIX + slot, label);
        }
    }

    // The display value for a slot: its stored label when a SELECT chose one, otherwise the raw value.
    public Object displayValue(String slot) {
        Object label = collectedSlots.get(SELECTION_LABEL_PREFIX + slot);
        return label != null ? label : collectedSlots.get(slot);
    }

    public Object resolveDataReference(DataReference ref) {
        if (ref == null || ref.source() == null) {
            return null;
        }
        return switch (ref.source()) {
            case SLOT -> ref.key() == null ? null : collectedSlots.get(ref.key());
            case CONSTANT -> ref.value();
            case STEP_OUTPUT -> resolveStepOutput(ref.step(), ref.key());
        };
    }

    public Object resolveStepOutput(String stepId, String path) {
        if (stepId == null || stepId.isBlank()) {
            return null;
        }
        Object raw = stepOutputs.get(stepId);
        if (raw == null || path == null || path.isBlank()) {
            return raw;
        }
        if (raw instanceof Map<?, ?> map && !map.containsKey(path.split("\\.")[0])) {
            FlowStep producer = findStep(stepId);
            if (producer != null && path.equals(producer.saveAs())) {
                return raw;
            }
        }
        Object traversed = navigatePath(raw, path);
        if (traversed == null) {
            FlowStep producer = findStep(stepId);
            if (producer != null && path.equals(producer.saveAs())) {
                return raw;
            }
        }
        return traversed;
    }

    public FlowStep findStep(String stepId) {
        if (flowDefinition == null || flowDefinition.steps() == null || stepId == null) {
            return null;
        }
        for (FlowStep s : flowDefinition.steps()) {
            if (stepId.equals(s.id())) {
                return s;
            }
        }
        return null;
    }

    public static Object navigatePath(Object root, String path) {
        if (root == null || path == null || path.isBlank()) {
            return root;
        }
        Object current = root;
        for (String segment : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    public void recordToolExecution(String toolName, boolean ok, String message) {
        toolExecutions.add(new ToolExecutionSummary(toolName, ok, message));
    }

    public void addTokenUsage(TokenUsage usage) {
        if (usage != null) {
            this.accumulatedTokenUsage = this.accumulatedTokenUsage.plus(usage);
        }
    }

    public void consumeTurnInterpretation() {
        this.interpretation = null;
    }
}
