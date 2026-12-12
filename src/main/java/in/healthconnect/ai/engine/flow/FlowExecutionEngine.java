package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.StepExecutionResult.Status;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 3 generic configuration-driven Flow Execution Engine.
 * Orchestrates {@link FlowDefinition} steps using {@link FlowStepExecutor}s and
 * persists state transitions via {@link AiConversationStateService}.
 */
@Service
public class FlowExecutionEngine {

    private static final Logger log = LoggerFactory.getLogger(FlowExecutionEngine.class);
    private static final String CATCH_ALL_INTENT = "GENERAL";

    private final AiConversationStateService stateService;
    private final LlmService llmService;
    private final Map<StepType, FlowStepExecutor> executors;
    private final int maxTransitions;

    @Autowired
    public FlowExecutionEngine(
            AiConversationStateService stateService,
            LlmService llmService,
            List<FlowStepExecutor> stepExecutors,
            @Value("${ai.flow.max-transitions:15}") int maxTransitions
    ) {
        this.stateService = stateService;
        this.llmService = llmService;
        this.maxTransitions = maxTransitions > 0 ? maxTransitions : 15;
        this.executors = new EnumMap<>(StepType.class);
        if (stepExecutors != null) {
            for (FlowStepExecutor executor : stepExecutors) {
                this.executors.put(executor.supportedType(), executor);
            }
        }
    }

    public FlowExecutionResult process(
            AiConversation conversation,
            String userRef,
            String userMessage,
            ResumedConversationState resumed,
            List<ChatTurn> recentHistory,
            InterpretationOutcome outcome
    ) {
        String sessionId = conversation.getSessionId();
        Integer convId = conversation.getId();

        if (outcome == null || !outcome.valid() || outcome.result() == null) {
            String error = outcome != null && outcome.error() != null
                    ? outcome.error()
                    : "Invalid message interpretation";
            return pauseWithClarification(sessionId, resumed,
                    "I didn't quite understand that. Could you please rephrase?", error);
        }

        InterpretationResult interp = outcome.result();
        boolean hasActiveFlow = resumed != null
                && resumed.state() != null
                && resumed.state().status() == FlowExecutionStatus.ACTIVE
                && resumed.pinnedFlow() != null;

        if (!hasActiveFlow) {
            log.info("[FLOW_ENGINE] session={} noActiveFlow action={} intent={}",
                    sessionId, interp.action(), interp.intent());
            return handleNoActiveFlow(convId, sessionId, userRef, userMessage, recentHistory, interp);
        }

        log.info("[FLOW_ENGINE] session={} activeIntent={} currentStep={} action={}",
                sessionId, resumed.state().activeIntent(), resumed.state().currentStepId(), interp.action());
        return handleActiveFlow(convId, sessionId, userRef, userMessage, resumed, recentHistory, interp);
    }

    private FlowExecutionResult handleNoActiveFlow(
            Integer convId,
            String sessionId,
            String userRef,
            String userMessage,
            List<ChatTurn> recentHistory,
            InterpretationResult interp
    ) {
        return switch (interp.action()) {
            case START_INTENT -> {
                if (CATCH_ALL_INTENT.equalsIgnoreCase(interp.intent())) {
                    stateService.startIntent(convId, userRef, CATCH_ALL_INTENT, Map.of());
                    yield answerGeneralChat(sessionId, CATCH_ALL_INTENT, recentHistory, userMessage);
                }
                ConversationStateView started = stateService.startIntent(
                        convId, userRef, interp.intent(), interp.extractedSlots());
                FlowDefinition flow = stateService.loadPinnedFlowDefinition(started);
                FlowExecutionContext ctx = contextFrom(started, flow, userRef, null, userMessage);
                yield executeLoop(sessionId, ctx);
            }
            case ASK_QUESTION -> answerGeneralChat(sessionId, CATCH_ALL_INTENT, recentHistory, userMessage);
            default -> new FlowExecutionResult(
                    sessionId,
                    "How can I help you today? I can assist with hospital questions or booking an appointment.",
                    null,
                    null,
                    FlowExecutionStatus.IDLE,
                    false,
                    false,
                    false,
                    List.of(),
                    null,
                    List.of(),
                    TokenUsage.none(),
                    null
            );
        };
    }

    private FlowExecutionResult handleActiveFlow(
            Integer convId,
            String sessionId,
            String userRef,
            String userMessage,
            ResumedConversationState resumed,
            List<ChatTurn> recentHistory,
            InterpretationResult interp
    ) {
        ConversationStateView state = resumed.state();
        FlowDefinition flow = resumed.pinnedFlow();

        return switch (interp.action()) {
            case CANCEL_FLOW -> {
                stateService.cancelFlow(convId, userRef);
                yield new FlowExecutionResult(
                        sessionId,
                        "Okay, I have cancelled your current request. Let me know if you need anything else.",
                        state.activeIntent(),
                        null,
                        FlowExecutionStatus.CANCELLED,
                        false,
                        false,
                        false,
                        List.of(),
                        null,
                        List.of(),
                        TokenUsage.none(),
                        null
                );
            }
            case ASK_QUESTION -> {
                LlmResponse llm = llmService.complete(AiPrompts.GENERAL_CHAT, recentHistory, userMessage);
                String answer = (llm != null && llm.reply() != null && !llm.reply().isBlank())
                        ? llm.reply()
                        : "I can help with that once we continue your request.";
                TokenUsage usage = llm != null && llm.usage() != null ? llm.usage() : TokenUsage.none();
                yield new FlowExecutionResult(
                        sessionId,
                        answer,
                        state.activeIntent(),
                        state.currentStepId(),
                        FlowExecutionStatus.ACTIVE,
                        !state.confirmationPending(),
                        state.confirmationPending(),
                        false,
                        state.availableOptions(),
                        state.pendingSuggestion(),
                        List.of(),
                        usage,
                        null
                );
            }
            case SWITCH_INTENT -> {
                if (CATCH_ALL_INTENT.equalsIgnoreCase(interp.intent())) {
                    stateService.switchIntent(convId, userRef, CATCH_ALL_INTENT, Map.of());
                    yield answerGeneralChat(sessionId, CATCH_ALL_INTENT, recentHistory, userMessage);
                }
                ConversationStateView switched = stateService.switchIntent(
                        convId, userRef, interp.intent(), interp.extractedSlots());
                FlowDefinition targetFlow = stateService.loadPinnedFlowDefinition(switched);
                FlowExecutionContext ctx = contextFrom(switched, targetFlow, userRef, null, userMessage);
                yield executeLoop(sessionId, ctx);
            }
            case CHANGE_VALUE -> handleChangeValue(sessionId, userRef, state, flow, interp, userMessage);
            case UNKNOWN -> pauseWithClarification(sessionId, resumed,
                    "I didn't quite catch that. Could you please clarify?", null);
            case PROVIDE_INPUT, SELECT_OPTION, ACCEPT_SUGGESTION, REJECT_SUGGESTION,
                 CONFIRM_ACTION, DECLINE_ACTION -> {
                FlowExecutionContext ctx = contextFrom(state, flow, userRef, interp, userMessage);
                yield executeLoop(sessionId, ctx);
            }
            case START_INTENT -> pauseWithClarification(sessionId, resumed,
                    "We already have an active request in progress. Please continue or say cancel.",
                    "Cannot start a new intent while active");
        };
    }

    private FlowExecutionResult handleChangeValue(
            String sessionId,
            String userRef,
            ConversationStateView state,
            FlowDefinition flow,
            InterpretationResult interp,
            String userMessage
    ) {
        FlowStep collectStep = findCollectStepForSlot(flow, interp.slot());
        if (collectStep == null) {
            return pauseWithClarification(sessionId, new ResumedConversationState(state, flow),
                    "That field cannot be changed directly.", "Slot is not a COLLECT step: " + interp.slot());
        }

        // Validate and normalize the new value using the COLLECT executor without advancing past current step.
        FlowExecutionContext validationCtx = contextFrom(state, flow, userRef, interp, userMessage);
        FlowStepExecutor collectExecutor = executors.get(StepType.COLLECT);
        if (collectExecutor == null) {
            return failFlow(sessionId, validationCtx, "COLLECT executor not configured");
        }
        StepExecutionResult validation = collectExecutor.execute(validationCtx, collectStep);
        if (validation.status() != Status.CONTINUE) {
            return new FlowExecutionResult(
                    sessionId,
                    validation.message(),
                    state.activeIntent(),
                    state.currentStepId(),
                    FlowExecutionStatus.ACTIVE,
                    true,
                    false,
                    false,
                    state.availableOptions(),
                    state.pendingSuggestion(),
                    List.of(),
                    TokenUsage.none(),
                    validation.error()
            );
        }

        Object normalizedValue = validationCtx.getCollectedSlots().get(interp.slot());
        stateService.updateCollectedSlots(state.conversationId(), userRef, Map.of(interp.slot(), normalizedValue));

        // Re-present the current step (e.g., refreshed confirmation summary or current prompt).
        FlowExecutionContext refreshCtx = contextFrom(
                stateService.findState(state.conversationId(), userRef).orElse(state),
                flow,
                userRef,
                null,
                userMessage
        );
        refreshCtx.setConfirmationPending(false);
        refreshCtx.setPendingConfirmation(Map.of());
        return executeLoop(sessionId, refreshCtx);
    }

    private FlowExecutionResult executeLoop(String sessionId, FlowExecutionContext context) {
        for (int transitions = 0; transitions < maxTransitions; transitions++) {
            FlowStep step = context.findStep(context.getCurrentStepId());
            if (step == null) {
                return failFlow(sessionId, context, "Missing step in flow definition: " + context.getCurrentStepId());
            }
            FlowStepExecutor executor = executors.get(step.type());
            if (executor == null) {
                return failFlow(sessionId, context, "No executor registered for step type: " + step.type());
            }

            StepExecutionResult stepResult;
            log.info("[FLOW_ENGINE] session={} transition={} step={} type={}",
                    sessionId, transitions, step.id(), step.type());
            try {
                stepResult = executor.execute(context, step);
            } catch (ResponseStatusException e) {
                return failFlow(sessionId, context, e.getReason() != null ? e.getReason() : e.getMessage());
            } catch (Exception e) {
                log.warn("[FLOW_ENGINE] step '{}' failed unexpectedly: {}", step.id(), e.getMessage());
                return failFlow(sessionId, context, "Unexpected error during step: " + step.id());
            }

            log.info("[FLOW_ENGINE] session={} step={} outcome={}", sessionId, step.id(), stepResult.status());
            switch (stepResult.status()) {
                case CONTINUE -> {
                    FlowStep next = nextStepAfter(context.getFlowDefinition(), step.id());
                    persistIntermediateState(context, next != null ? next.id() : null);
                    if (next == null) {
                        stateService.completeFlow(context.getConversationId(), context.getUserRef());
                        return new FlowExecutionResult(
                                sessionId,
                                "Completed.",
                                context.getActiveIntent(),
                                null,
                                FlowExecutionStatus.COMPLETED,
                                false,
                                false,
                                true,
                                List.of(),
                                null,
                                context.getToolExecutions(),
                                context.getAccumulatedTokenUsage(),
                                null
                        );
                    }
                    context.setCurrentStepId(next.id());
                }
                case WAIT_INPUT -> {
                    persistIntermediateState(context, step.id());
                    return new FlowExecutionResult(
                            sessionId,
                            stepResult.message(),
                            context.getActiveIntent(),
                            step.id(),
                            FlowExecutionStatus.ACTIVE,
                            true,
                            false,
                            false,
                            context.getAvailableOptions(),
                            context.getPendingSuggestion(),
                            context.getToolExecutions(),
                            context.getAccumulatedTokenUsage(),
                            null
                    );
                }
                case WAIT_CONFIRMATION -> {
                    persistIntermediateState(context, step.id());
                    return new FlowExecutionResult(
                            sessionId,
                            stepResult.message(),
                            context.getActiveIntent(),
                            step.id(),
                            FlowExecutionStatus.ACTIVE,
                            false,
                            true,
                            false,
                            List.of(),
                            null,
                            context.getToolExecutions(),
                            context.getAccumulatedTokenUsage(),
                            null
                    );
                }
                case COMPLETED -> {
                    persistIntermediateState(context, null);
                    stateService.completeFlow(context.getConversationId(), context.getUserRef());
                    return new FlowExecutionResult(
                            sessionId,
                            stepResult.message(),
                            context.getActiveIntent(),
                            null,
                            FlowExecutionStatus.COMPLETED,
                            false,
                            false,
                            true,
                            List.of(),
                            null,
                            context.getToolExecutions(),
                            context.getAccumulatedTokenUsage(),
                            null
                    );
                }
                case FAILED -> {
                    return failFlowWithMessage(sessionId, context, stepResult.message(), stepResult.error());
                }
            }
        }
        return failFlow(sessionId, context, "Maximum flow transition limit (" + maxTransitions + ") exceeded");
    }

    private void persistIntermediateState(FlowExecutionContext context, String stepId) {
        if (!context.getCollectedSlots().isEmpty()) {
            stateService.updateCollectedSlots(
                    context.getConversationId(), context.getUserRef(), context.getCollectedSlots());
        }
        stateService.updateStepState(
                context.getConversationId(),
                context.getUserRef(),
                stepId,
                context.getStepOutputs(),
                context.getAvailableOptions(),
                context.getSelectedOption(),
                context.getPendingSuggestion(),
                context.isConfirmationPending(),
                context.getPendingConfirmation()
        );
    }

    private FlowExecutionResult failFlow(String sessionId, FlowExecutionContext context, String errorReason) {
        return failFlowWithMessage(
                sessionId,
                context,
                "Sorry, I ran into an issue processing your request. Please try starting over.",
                errorReason
        );
    }

    private FlowExecutionResult failFlowWithMessage(
            String sessionId,
            FlowExecutionContext context,
            String userMessage,
            String errorReason
    ) {
        try {
            stateService.failFlow(context.getConversationId(), context.getUserRef());
        } catch (Exception ignored) {
            // Preserve safe error return even if state update fails
        }
        String safeUserMsg = (userMessage == null || userMessage.isBlank())
                ? "Sorry, I could not complete your request."
                : userMessage;
        return new FlowExecutionResult(
                sessionId,
                safeUserMsg,
                context.getActiveIntent(),
                context.getCurrentStepId(),
                FlowExecutionStatus.FAILED,
                false,
                false,
                false,
                List.of(),
                null,
                context.getToolExecutions(),
                context.getAccumulatedTokenUsage(),
                errorReason
        );
    }

    private FlowExecutionResult answerGeneralChat(
            String sessionId,
            String intent,
            List<ChatTurn> recentHistory,
            String userMessage
    ) {
        LlmResponse llm = llmService.complete(AiPrompts.GENERAL_CHAT, recentHistory, userMessage);
        String reply = (llm != null && llm.reply() != null && !llm.reply().isBlank())
                ? llm.reply()
                : "How can I help you with HealthConnect today?";
        TokenUsage usage = llm != null && llm.usage() != null ? llm.usage() : TokenUsage.none();
        return new FlowExecutionResult(
                sessionId,
                reply,
                intent,
                null,
                FlowExecutionStatus.IDLE,
                false,
                false,
                false,
                List.of(),
                null,
                List.of(),
                usage,
                null
        );
    }

    private FlowExecutionResult pauseWithClarification(
            String sessionId,
            ResumedConversationState resumed,
            String message,
            String error
    ) {
        ConversationStateView state = resumed != null ? resumed.state() : null;
        boolean active = state != null && state.status() == FlowExecutionStatus.ACTIVE;
        return new FlowExecutionResult(
                sessionId,
                message,
                state != null ? state.activeIntent() : null,
                state != null ? state.currentStepId() : null,
                state != null ? state.status() : FlowExecutionStatus.IDLE,
                active && !state.confirmationPending(),
                active && state.confirmationPending(),
                false,
                state != null ? state.availableOptions() : List.of(),
                state != null ? state.pendingSuggestion() : null,
                List.of(),
                TokenUsage.none(),
                error
        );
    }

    private FlowExecutionContext contextFrom(
            ConversationStateView state,
            FlowDefinition flow,
            String userRef,
            InterpretationResult interp,
            String rawUserMessage
    ) {
        return new FlowExecutionContext(
                state.conversationId(),
                userRef,
                state.activeIntent(),
                flow,
                state.currentStepId(),
                state.collectedSlots(),
                state.stepOutputs(),
                state.availableOptions(),
                state.selectedOption(),
                state.pendingSuggestion(),
                state.confirmationPending(),
                state.pendingConfirmation(),
                interp,
                rawUserMessage
        );
    }

    private FlowStep nextStepAfter(FlowDefinition flow, String currentStepId) {
        if (flow == null || flow.steps() == null || currentStepId == null) {
            return null;
        }
        List<FlowStep> steps = flow.steps();
        for (int i = 0; i < steps.size(); i++) {
            if (currentStepId.equals(steps.get(i).id())) {
                return (i + 1 < steps.size()) ? steps.get(i + 1) : null;
            }
        }
        return null;
    }

    private FlowStep findCollectStepForSlot(FlowDefinition flow, String slot) {
        if (flow == null || flow.steps() == null || slot == null) {
            return null;
        }
        for (FlowStep s : flow.steps()) {
            if (s.type() == StepType.COLLECT && slot.equals(s.slot())) {
                return s;
            }
        }
        return null;
    }
}
