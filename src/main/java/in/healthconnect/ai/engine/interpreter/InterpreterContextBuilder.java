package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.intent.entity.AgentMode;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Builds an {@link InterpreterContext} from the current conversation/flow state,
 * enabled intents in {@link AiIntentRepository}, and their active flows in {@link AiIntentFlowRepository}.
 * <p>
 * Candidates in {@code allowedIntents}: {@code GENERAL} (catch-all), AGENT-mode intents (no flow
 * needed - LLM + tools se chalte), and FLOW intents with a valid, parseable active flow
 * (verified by {@link FlowDefinitionValidator}).
 */
@Component
@RequiredArgsConstructor
public class InterpreterContextBuilder {

    private static final Logger log = LoggerFactory.getLogger(InterpreterContextBuilder.class);
    private static final String CATCH_ALL_INTENT = "GENERAL";

    private final AiIntentRepository intentRepository;
    private final AiIntentFlowRepository flowRepository;
    private final FlowDefinitionValidator flowDefinitionValidator;

    public InterpreterContext buildFromState(ResumedConversationState resumed, List<ChatTurn> recentHistory) {
        if (resumed == null || resumed.state() == null || resumed.state().status() != FlowExecutionStatus.ACTIVE) {
            return build(new ContextInput(null, null, null, List.of(), null, false, Map.of(), recentHistory));
        }
        ConversationStateView state = resumed.state();
        return build(new ContextInput(
                state.activeIntent(),
                resumed.pinnedFlow(),
                state.currentStepId(),
                state.availableOptions(),
                state.pendingSuggestion(),
                state.confirmationPending(),
                state.collectedSlots(),
                recentHistory));
    }

    // Interpreter context banane ke inputs ek param-object me (pehle build ke 7-8 params the).
    public record ContextInput(
            String activeIntent,
            FlowDefinition flowDefinition,
            String currentStepId,
            List<OptionItem> availableOptions,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            Map<String, Object> collectedSlots,
            List<ChatTurn> recentHistory
    ) {
    }

    public InterpreterContext build(ContextInput in) {
        String activeIntent = in.activeIntent();
        FlowDefinition flowDefinition = in.flowDefinition();
        String currentStepId = in.currentStepId();
        List<OptionItem> availableOptions = in.availableOptions();
        OptionItem pendingSuggestion = in.pendingSuggestion();
        boolean confirmationPending = in.confirmationPending();
        Map<String, Object> collectedSlots = in.collectedSlots();
        List<ChatTurn> recentHistory = in.recentHistory();
        List<AiIntent> enabledIntents = intentRepository.findByEnabledTrueOrderByIdAsc();
        List<IntentInfo> allowedIntents = new ArrayList<>();
        Map<String, List<SlotDefinition>> intentExtractableSlots = new LinkedHashMap<>();
        Map<String, List<SlotDefinition>> hintableSlots = new LinkedHashMap<>();

        resolveCandidateIntentsAndSlots(enabledIntents, allowedIntents, intentExtractableSlots, hintableSlots);

        StepType currentStepType = null;
        String expectedSlot = null;
        Set<String> activeFlowStateKeys = new LinkedHashSet<>();

        if (flowDefinition != null && flowDefinition.steps() != null) {
            for (FlowStep step : flowDefinition.steps()) {
                collectActiveFlowStateKeys(step, activeFlowStateKeys);
                if (currentStepId != null && currentStepId.equals(step.id())) {
                    currentStepType = step.type();
                    expectedSlot = resolveExpectedSlot(step);
                }
            }
        }

        log.info("[CONTEXT] built activeIntent={} stepId={} stepType={} expectedSlot={} allowedIntents={} options={} pendingSuggestion={} confirmationPending={}",
                activeIntent, currentStepId, currentStepType, expectedSlot,
                allowedIntents.stream().map(IntentInfo::name).toList(),
                availableOptions != null ? availableOptions.size() : 0,
                pendingSuggestion != null ? pendingSuggestion.id() : null,
                confirmationPending);

        return InterpreterContext.builder()
                .activeIntent(activeIntent)
                .currentStepId(currentStepId)
                .currentStepType(currentStepType)
                .expectedSlot(expectedSlot)
                .availableOptions(availableOptions)
                .pendingSuggestion(pendingSuggestion)
                .confirmationPending(confirmationPending)
                .allowedIntents(allowedIntents)
                .declaredSlots(activeFlowStateKeys)
                .intentExtractableSlots(intentExtractableSlots)
                .collectedSlots(collectedSlots)
                .recentHistory(recentHistory)
                .hintableSlots(hintableSlots)
                .build();
    }

    private void resolveCandidateIntentsAndSlots(
            List<AiIntent> enabledIntents,
            List<IntentInfo> allowedIntents,
            Map<String, List<SlotDefinition>> intentExtractableSlots,
            Map<String, List<SlotDefinition>> hintableSlots
    ) {
        if (enabledIntents == null || enabledIntents.isEmpty()) {
            return;
        }
        List<Integer> intentIds = enabledIntents.stream()
                .map(AiIntent::getId)
                .filter(Objects::nonNull)
                .toList();

        Map<Integer, AiIntentFlow> latestFlowByIntentId = new LinkedHashMap<>();
        if (!intentIds.isEmpty()) {
            for (AiIntentFlow flow : flowRepository.findByIntent_IdInAndActiveTrueOrderByIdDesc(intentIds)) {
                if (flow.getIntent() != null && flow.getIntent().getId() != null) {
                    latestFlowByIntentId.putIfAbsent(flow.getIntent().getId(), flow);
                }
            }
        }

        for (AiIntent intent : enabledIntents) {
            if (intent.getName() == null || intent.getName().isBlank()) {
                continue;
            }
            String intentName = intent.getName().trim();
            if (CATCH_ALL_INTENT.equalsIgnoreCase(intentName)) {
                allowedIntents.add(new IntentInfo(intentName, intent.getDescription()));
                intentExtractableSlots.put(intentName, List.of());
                hintableSlots.put(intentName, List.of());
                continue;
            }

            // AGENT intent ka koi flow nahi hota — description se hi routing candidate (LLM + tools se chalta).
            if (intent.getMode() == AgentMode.AGENT) {
                allowedIntents.add(new IntentInfo(intentName, intent.getDescription()));
                intentExtractableSlots.put(intentName, List.of());
                hintableSlots.put(intentName, List.of());
                continue;
            }

            AiIntentFlow activeFlow = intent.getId() == null ? null : latestFlowByIntentId.get(intent.getId());
            if (activeFlow == null) {
                log.debug("[INTERPRETER] excluding intent '{}' without active flow", intentName);
                continue;
            }

            FlowDefinition definition = validateFlowDefinition(intentName, activeFlow);
            if (definition == null) {
                continue;
            }

            allowedIntents.add(new IntentInfo(intentName, intent.getDescription()));
            intentExtractableSlots.put(intentName, extractCollectSlots(definition));
            hintableSlots.put(intentName, extractHintableSlots(definition));
        }
    }

    // SELECT steps' saveAs fields: values the user may name up front but that are chosen from a list later.
    private List<SlotDefinition> extractHintableSlots(FlowDefinition definition) {
        Map<String, SlotDefinition> uniqueSlots = new LinkedHashMap<>();
        for (FlowStep step : definition.steps()) {
            if (step.type() == StepType.SELECT && step.saveAs() != null && !step.saveAs().isBlank()) {
                String slotName = step.saveAs().trim();
                uniqueSlots.putIfAbsent(slotName, new SlotDefinition(slotName, step.valueType()));
            }
        }
        return new ArrayList<>(uniqueSlots.values());
    }

    private FlowDefinition validateFlowDefinition(String intentName, AiIntentFlow activeFlow) {
        try {
            return flowDefinitionValidator.validate(activeFlow.getFlowDefinition());
        } catch (Exception e) {
            log.warn("[INTERPRETER] excluding intent '{}' due to invalid flow definition: {}", intentName, e.getMessage());
            return null;
        }
    }

    private List<SlotDefinition> extractCollectSlots(FlowDefinition definition) {
        Map<String, SlotDefinition> uniqueSlots = new LinkedHashMap<>();
        for (FlowStep step : definition.steps()) {
            if (step.type() == StepType.COLLECT && step.slot() != null && !step.slot().isBlank()) {
                String slotName = step.slot().trim();
                uniqueSlots.putIfAbsent(slotName, new SlotDefinition(slotName, step.valueType()));
            }
        }
        return new ArrayList<>(uniqueSlots.values());
    }

    // Active-flow patient-input slots include ONLY StepType.COLLECT step.slot() fields.
    // Tool/SELECT saveAs outputs are never treated as patient-input slots.
    private void collectActiveFlowStateKeys(FlowStep step, Set<String> stateKeys) {
        if (step.type() == StepType.COLLECT && step.slot() != null && !step.slot().isBlank()) {
            stateKeys.add(step.slot().trim());
        }
    }

    private String resolveExpectedSlot(FlowStep step) {
        if (step.type() == StepType.COLLECT && step.slot() != null && !step.slot().isBlank()) {
            return step.slot().trim();
        }
        // A SELECT step is "expecting" its saveAs slot, so a change/reset request can target it before it is chosen.
        if (step.type() == StepType.SELECT && step.saveAs() != null && !step.saveAs().isBlank()) {
            return step.saveAs().trim();
        }
        return null;
    }
}
