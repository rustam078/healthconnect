package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.StepExecutionResult.Status;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.prompt.ResponseLimits;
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
import java.util.HashMap;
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

    public FlowExecutionResult process(FlowTurn turn) {
        String sessionId = turn.sessionId();
        InterpretationOutcome outcome = turn.outcome();
        ResumedConversationState resumed = turn.resumed();

        if (outcome == null || !outcome.valid() || outcome.result() == null) {
            String error = outcome != null && outcome.error() != null
                    ? outcome.error()
                    : "Invalid message interpretation";
            return pauseWithClarification(sessionId, resumed,
                    "Sorry, I didn't catch that — please try again. "
                            + currentStepReprompt(resumed != null ? resumed.state() : null),
                    error);
        }

        InterpretationResult interp = outcome.result();
        boolean hasActiveFlow = resumed != null
                && resumed.state() != null
                && resumed.state().status() == FlowExecutionStatus.ACTIVE
                && resumed.pinnedFlow() != null;

        if (!hasActiveFlow) {
            log.info("[FLOW_ENGINE] session={} noActiveFlow action={} intent={}",
                    sessionId, interp.action(), interp.intent());
            return handleNoActiveFlow(turn);
        }

        log.info("[FLOW_ENGINE] session={} activeIntent={} currentStep={} action={}",
                sessionId, resumed.state().activeIntent(), resumed.state().currentStepId(), interp.action());
        return handleActiveFlow(turn);
    }

    private FlowExecutionResult handleNoActiveFlow(FlowTurn turn) {
        Integer convId = turn.conversationId();
        String sessionId = turn.sessionId();
        String userRef = turn.userRef();
        String userMessage = turn.userMessage();
        List<ChatTurn> recentHistory = turn.recentHistory();
        InterpretationResult interp = turn.interp();
        return switch (interp.action()) {
            case START_INTENT -> {
                if (CATCH_ALL_INTENT.equalsIgnoreCase(interp.intent())) {
                    stateService.startIntent(convId, userRef, CATCH_ALL_INTENT, Map.of());
                    yield answerGeneralChat(sessionId, CATCH_ALL_INTENT, recentHistory, userMessage);
                }
                ConversationStateView started = stateService.startIntent(
                        convId, userRef, interp.intent(), interp.extractedSlots());
                if (!interp.mentions().isEmpty()) {
                    started = stateService.recordHints(convId, userRef, interp.mentions());
                }
                FlowDefinition flow = stateService.loadPinnedFlowDefinition(started);
                FlowExecutionContext ctx = contextFrom(started, flow, turn, null);
                yield executeLoop(sessionId, ctx);
            }
            case ASK_QUESTION -> answerGeneralChat(sessionId, CATCH_ALL_INTENT, recentHistory, userMessage);
            default -> FlowExecutionResult.builder()
                    .sessionId(sessionId)
                    .reply("How can I help you today? I can assist with hospital questions or booking an appointment.")
                    .status(FlowExecutionStatus.IDLE)
                    .availableOptions(List.of())
                    .toolExecutions(List.of())
                    .tokenUsage(TokenUsage.none())
                    .build();
        };
    }

    private FlowExecutionResult handleActiveFlow(FlowTurn turn) {
        Integer convId = turn.conversationId();
        String sessionId = turn.sessionId();
        String userRef = turn.userRef();
        String userMessage = turn.userMessage();
        List<ChatTurn> recentHistory = turn.recentHistory();
        InterpretationResult interp = turn.interp();
        ResumedConversationState resumed = turn.resumed();
        ConversationStateView state = resumed.state();
        FlowDefinition flow = resumed.pinnedFlow();

        return switch (interp.action()) {
            case CANCEL_FLOW -> {
                stateService.cancelFlow(convId, userRef);
                yield FlowExecutionResult.builder()
                        .sessionId(sessionId)
                        .reply("Okay, I have cancelled your current request. Let me know if you need anything else.")
                        .intent(state.activeIntent())
                        .status(FlowExecutionStatus.CANCELLED)
                        .availableOptions(List.of())
                        .toolExecutions(List.of())
                        .tokenUsage(TokenUsage.none())
                        .build();
            }
            case ASK_QUESTION -> {
                // SELECT (grounded) ya LIST (deterministic) step apna executor chalaye.
                if (isSelectStep(flow, state.currentStepId()) || isListStep(flow, state.currentStepId())) {
                    FlowExecutionContext ctx = contextFrom(state, flow, turn, interp);
                    yield executeLoop(sessionId, ctx);
                }
                LlmResponse llm = llmService.complete(
                        AiPrompts.GENERAL_CHAT, recentHistory, userMessage, ResponseLimits.GENERAL_ANSWER_TOKENS);
                String answer = (llm != null && llm.reply() != null && !llm.reply().isBlank())
                        ? llm.reply()
                        : "I can help with that once we continue your request.";
                TokenUsage usage = llm != null && llm.usage() != null ? llm.usage() : TokenUsage.none();
                yield FlowExecutionResult.builder()
                        .sessionId(sessionId)
                        .reply(answer)
                        .intent(state.activeIntent())
                        .currentStepId(state.currentStepId())
                        .status(FlowExecutionStatus.ACTIVE)
                        .waitingForInput(!state.confirmationPending())
                        .waitingForConfirmation(state.confirmationPending())
                        .availableOptions(state.availableOptions())
                        .pendingSuggestion(state.pendingSuggestion())
                        .toolExecutions(List.of())
                        .tokenUsage(usage)
                        .build();
            }
            case SWITCH_INTENT -> {
                if (CATCH_ALL_INTENT.equalsIgnoreCase(interp.intent())) {
                    stateService.switchIntent(convId, userRef, CATCH_ALL_INTENT, Map.of());
                    yield answerGeneralChat(sessionId, CATCH_ALL_INTENT, recentHistory, userMessage);
                }
                ConversationStateView switched = stateService.switchIntent(
                        convId, userRef, interp.intent(), interp.extractedSlots());
                if (!interp.mentions().isEmpty()) {
                    switched = stateService.recordHints(convId, userRef, interp.mentions());
                }
                FlowDefinition targetFlow = stateService.loadPinnedFlowDefinition(switched);
                FlowExecutionContext ctx = contextFrom(switched, targetFlow, turn, null);
                yield executeLoop(sessionId, ctx);
            }
            case CHANGE_VALUE -> handleChangeValue(turn, state, flow);
            case UNKNOWN -> {
                // LIST ("more"/number) pe UNKNOWN bhi executor ko do, pause nahi.
                if (isListStep(flow, state.currentStepId())) {
                    FlowExecutionContext ctx = contextFrom(state, flow, turn, interp);
                    yield executeLoop(sessionId, ctx);
                }
                yield pauseWithClarification(sessionId, resumed,
                        "Sorry, I didn't quite get that. " + currentStepReprompt(state),
                        "Out of scope or unclear message");
            }
            case PROVIDE_INPUT, SELECT_OPTION, ACCEPT_SUGGESTION, REJECT_SUGGESTION,
                 CONFIRM_ACTION, DECLINE_ACTION -> {
                // Extra values named alongside the answer are kept: COLLECT values (e.g. a date) pre-fill
                // their slot so that step auto-skips; SELECT values (e.g. a time) become hints for later steps.
                ConversationStateView current = state;
                if (!interp.extractedSlots().isEmpty()) {
                    current = stateService.updateCollectedSlots(convId, userRef, interp.extractedSlots());
                }
                if (!interp.mentions().isEmpty()) {
                    current = stateService.recordHints(convId, userRef, interp.mentions());
                }
                FlowExecutionContext ctx = contextFrom(current, flow, turn, interp);
                yield executeLoop(sessionId, ctx);
            }
            case START_INTENT -> pauseWithClarification(sessionId, resumed,
                    "We already have an active request in progress. Please continue or say cancel.",
                    "Cannot start a new intent while active");
        };
    }

    private FlowExecutionResult handleChangeValue(FlowTurn turn, ConversationStateView state, FlowDefinition flow) {
        String sessionId = turn.sessionId();
        String userRef = turn.userRef();
        InterpretationResult interp = turn.interp();
        FlowStep collectStep = findCollectStepForSlot(flow, interp.slot());
        FlowStep selectStep = collectStep != null ? null : findSelectStepForSlot(flow, interp.slot());
        FlowStep targetStep = collectStep != null ? collectStep : selectStep;
        if (targetStep == null) {
            return pauseWithClarification(sessionId, new ResumedConversationState(state, flow),
                    "That field cannot be changed directly.", "Slot cannot be changed: " + interp.slot());
        }
        // Usi message me naam kiye doosre slots bhi hints ban jaate hain (jaise "doctor ko B at 3pm karo").
        if (!interp.mentions().isEmpty()) {
            stateService.recordHints(state.conversationId(), userRef, interp.mentions());
        }
        // Koi nayi value nahi di ("change the doctor") -> us step ko re-open karo taaki dobara chun sake.
        if (interp.value() == null || interp.value().isBlank()) {
            return reopenSlot(turn, state, flow, targetStep);
        }
        if (collectStep != null) {
            return changeCollectSlot(turn, state, flow, collectStep);
        }
        return changeSelectSlot(turn, state, flow, selectStep);
    }

    private FlowExecutionResult changeCollectSlot(FlowTurn turn, ConversationStateView state, FlowDefinition flow, FlowStep collectStep) {
        String sessionId = turn.sessionId();
        String userRef = turn.userRef();
        InterpretationResult interp = turn.interp();
        // COLLECT executor se nayi value validate + normalize karo, current step aage badhaye bina.
        FlowExecutionContext validationCtx = contextFrom(state, flow, turn, interp);
        FlowStepExecutor collectExecutor = executors.get(StepType.COLLECT);
        if (collectExecutor == null) {
            return failFlow(sessionId, validationCtx, "COLLECT executor not configured");
        }
        StepExecutionResult validation = collectExecutor.execute(validationCtx, collectStep);
        if (validation.status() != Status.CONTINUE) {
            return FlowExecutionResult.builder()
                    .sessionId(sessionId)
                    .reply(validation.message())
                    .intent(state.activeIntent())
                    .currentStepId(state.currentStepId())
                    .status(FlowExecutionStatus.ACTIVE)
                    .waitingForInput(true)
                    .availableOptions(state.availableOptions())
                    .pendingSuggestion(state.pendingSuggestion())
                    .toolExecutions(List.of())
                    .tokenUsage(TokenUsage.none())
                    .error(validation.error())
                    .build();
        }

        Object normalizedValue = validationCtx.getCollectedSlots().get(interp.slot());
        stateService.updateCollectedSlots(state.conversationId(), userRef, Map.of(interp.slot(), normalizedValue));

        // Current step dobara dikhao (jaise refreshed confirmation summary ya current prompt).
        FlowExecutionContext refreshCtx = contextFrom(
                stateService.findState(state.conversationId(), userRef).orElse(state), flow, turn, null);
        refreshCtx.setConfirmationPending(false);
        refreshCtx.setPendingConfirmation(Map.of());
        return executeLoop(sessionId, refreshCtx);
    }

    // Re-pick a SELECT slot (specialty/doctor/time): clear the old choice, seed the new value as a one-shot
    // hint, jump back to that step, and re-run forward (later steps re-evaluate against the new choice).
    private FlowExecutionResult changeSelectSlot(FlowTurn turn, ConversationStateView state, FlowDefinition flow, FlowStep selectStep) {
        String userRef = turn.userRef();
        InterpretationResult interp = turn.interp();
        // Nayi value ko hint ke roop me seed karo, phir step ko re-open karo taaki apne aap resolve ho jaye.
        stateService.recordHints(state.conversationId(), userRef, Map.of(interp.slot(), interp.value()));
        return reopenSlot(turn, state, flow, selectStep);
    }

    // Slot ki chosen value clear karo, uske step pe wapas jao, aur aage re-run karo taaki dobara collect ho.
    private FlowExecutionResult reopenSlot(FlowTurn turn, ConversationStateView state, FlowDefinition flow, FlowStep step) {
        String sessionId = turn.sessionId();
        String userRef = turn.userRef();
        String slot = turn.interp().slot();
        Map<String, Object> clear = new HashMap<>();
        clear.put(slot, null);
        clear.put(FlowExecutionContext.SELECTION_LABEL_PREFIX + slot, null);
        stateService.updateCollectedSlots(state.conversationId(), userRef, clear);

        ConversationStateView fresh = stateService.findState(state.conversationId(), userRef).orElse(state);
        FlowExecutionContext ctx = contextFrom(fresh, flow, turn, null);
        ctx.setCurrentStepId(step.id());
        ctx.setConfirmationPending(false);
        ctx.setPendingConfirmation(Map.of());
        ctx.setAvailableOptions(List.of());
        log.info("[FLOW_ENGINE] reopen slot={} -> re-run step={}", slot, step.id());
        return executeLoop(sessionId, ctx);
    }

    private FlowStep findSelectStepForSlot(FlowDefinition flow, String slot) {
        if (flow == null || flow.steps() == null || slot == null) {
            return null;
        }
        for (FlowStep s : flow.steps()) {
            if (s.type() == StepType.SELECT && slot.equals(s.saveAs())) {
                return s;
            }
        }
        return null;
    }

    // True when the step the flow is currently waiting on is a SELECT (so a question is answered from its options).
    private boolean isSelectStep(FlowDefinition flow, String stepId) {
        if (flow == null || flow.steps() == null || stepId == null) {
            return false;
        }
        return flow.steps().stream()
                .anyMatch(s -> stepId.equals(s.id()) && s.type() == StepType.SELECT);
    }

    // True when the paused step is a LIST — so "more"/a number/anything is routed to its own deterministic executor.
    private boolean isListStep(FlowDefinition flow, String stepId) {
        return isStepType(flow, stepId, StepType.LIST);
    }

    private boolean isStepType(FlowDefinition flow, String stepId, StepType type) {
        if (flow == null || flow.steps() == null || stepId == null) {
            return false;
        }
        return flow.steps().stream().anyMatch(s -> stepId.equals(s.id()) && s.type() == type);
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
                        return completedResult(sessionId, context, "Completed.");
                    }
                    context.setCurrentStepId(next.id());
                }
                case WAIT_INPUT -> {
                    persistIntermediateState(context, step.id());
                    return waitInputResult(sessionId, context, step, stepResult);
                }
                case WAIT_CONFIRMATION -> {
                    persistIntermediateState(context, step.id());
                    return confirmationResult(sessionId, context, step, stepResult);
                }
                case COMPLETED -> {
                    persistIntermediateState(context, null);
                    stateService.completeFlow(context.getConversationId(), context.getUserRef());
                    return completedResult(sessionId, context, stepResult.message());
                }
                case FAILED -> {
                    return failFlowWithMessage(sessionId, context, stepResult.message(), stepResult.error());
                }
                case GOTO -> {
                    clearSlotForStep(context, stepResult.targetStepId());
                    context.setAvailableOptions(List.of());
                    context.setPendingSuggestion(null);
                    persistIntermediateState(context, stepResult.targetStepId());
                    return gotoResult(sessionId, context, stepResult);
                }
            }
        }
        return failFlow(sessionId, context, "Maximum flow transition limit (" + maxTransitions + ") exceeded");
    }

    // Flow poora hua - COMPLETED result (message + tool executions + tokens).
    private FlowExecutionResult completedResult(String sessionId, FlowExecutionContext context, String message) {
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(message)
                .intent(context.getActiveIntent())
                .status(FlowExecutionStatus.COMPLETED)
                .completed(true)
                .availableOptions(List.of())
                .toolExecutions(context.getToolExecutions())
                .tokenUsage(context.getAccumulatedTokenUsage())
                .build();
    }

    // Step user-input ka wait kar raha - options + suggestion ke saath.
    private FlowExecutionResult waitInputResult(String sessionId, FlowExecutionContext context,
                                                FlowStep step, StepExecutionResult stepResult) {
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(stepResult.message())
                .intent(context.getActiveIntent())
                .currentStepId(step.id())
                .status(FlowExecutionStatus.ACTIVE)
                .waitingForInput(true)
                .availableOptions(context.getAvailableOptions())
                .pendingSuggestion(context.getPendingSuggestion())
                .toolExecutions(context.getToolExecutions())
                .tokenUsage(context.getAccumulatedTokenUsage())
                .build();
    }

    // CONFIRM step - yes/no ka wait.
    private FlowExecutionResult confirmationResult(String sessionId, FlowExecutionContext context,
                                                   FlowStep step, StepExecutionResult stepResult) {
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(stepResult.message())
                .intent(context.getActiveIntent())
                .currentStepId(step.id())
                .status(FlowExecutionStatus.ACTIVE)
                .waitingForConfirmation(true)
                .availableOptions(List.of())
                .toolExecutions(context.getToolExecutions())
                .tokenUsage(context.getAccumulatedTokenUsage())
                .build();
    }

    // GOTO - kisi aur step pe jump; us step pe wait.
    private FlowExecutionResult gotoResult(String sessionId, FlowExecutionContext context, StepExecutionResult stepResult) {
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(stepResult.message())
                .intent(context.getActiveIntent())
                .currentStepId(stepResult.targetStepId())
                .status(FlowExecutionStatus.ACTIVE)
                .waitingForInput(true)
                .availableOptions(List.of())
                .toolExecutions(context.getToolExecutions())
                .tokenUsage(context.getAccumulatedTokenUsage())
                .build();
    }

    // Clear a step's collected value (in state and context) so, on jumping back to it, it asks again.
    private void clearSlotForStep(FlowExecutionContext context, String stepId) {
        FlowStep target = context.findStep(stepId);
        if (target == null || target.slot() == null) {
            return;
        }
        Map<String, Object> clear = new HashMap<>();
        clear.put(target.slot(), null);
        clear.put(FlowExecutionContext.SELECTION_LABEL_PREFIX + target.slot(), null);
        stateService.updateCollectedSlots(context.getConversationId(), context.getUserRef(), clear);
        context.getCollectedSlots().remove(target.slot());
        context.getCollectedSlots().remove(FlowExecutionContext.SELECTION_LABEL_PREFIX + target.slot());
    }

    private void persistIntermediateState(FlowExecutionContext context, String stepId) {
        if (!context.getCollectedSlots().isEmpty()) {
            stateService.updateCollectedSlots(
                    context.getConversationId(), context.getUserRef(), context.getCollectedSlots());
        }
        stateService.replaceHints(context.getConversationId(), context.getUserRef(), context.getHints());
        stateService.updateStepState(
                context.getConversationId(),
                context.getUserRef(),
                new AiConversationStateService.StepStateUpdate(
                        stepId,
                        context.getStepOutputs(),
                        context.getAvailableOptions(),
                        context.getSelectedOption(),
                        context.getPendingSuggestion(),
                        context.isConfirmationPending(),
                        context.getPendingConfirmation()));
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
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(safeUserMsg)
                .intent(context.getActiveIntent())
                .currentStepId(context.getCurrentStepId())
                .status(FlowExecutionStatus.FAILED)
                .availableOptions(List.of())
                .toolExecutions(context.getToolExecutions())
                .tokenUsage(context.getAccumulatedTokenUsage())
                .error(errorReason)
                .build();
    }

    private FlowExecutionResult answerGeneralChat(
            String sessionId,
            String intent,
            List<ChatTurn> recentHistory,
            String userMessage
    ) {
        LlmResponse llm = llmService.complete(
                AiPrompts.GENERAL_CHAT, recentHistory, userMessage, ResponseLimits.GENERAL_ANSWER_TOKENS);
        String reply = (llm != null && llm.reply() != null && !llm.reply().isBlank())
                ? llm.reply()
                : "How can I help you with HealthConnect today?";
        TokenUsage usage = llm != null && llm.usage() != null ? llm.usage() : TokenUsage.none();
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(reply)
                .intent(intent)
                .status(FlowExecutionStatus.IDLE)
                .availableOptions(List.of())
                .toolExecutions(List.of())
                .tokenUsage(usage)
                .build();
    }

    // Agent se wapas aane pe rukey hue flow ko dobara prompt karo (step re-execute nahi, sirf re-display
    // taaki options/confirm wapas dikh jaayein aur user waise hi continue kar sake jahan chhoda tha).
    public FlowExecutionResult repromptAfterResume(String sessionId, ConversationStateView state) {
        String message = "Chaliye wapas aapki appointment booking par. " + currentStepReprompt(state);
        return pauseWithClarification(sessionId, new ResumedConversationState(state, null), message, null);
    }

    // A short, context-aware nudge back to exactly what the step is waiting for (suggestion / options /
    // confirm / last question), so an unclear reply guides the user instead of dead-ending. Hamesha "cancel"
    // ka escape-hatch bhi batata, taaki "bas"/"cancel" se user clean bahar aa sake.
    private String currentStepReprompt(ConversationStateView state) {
        if (state == null || state.status() != FlowExecutionStatus.ACTIVE) {
            return "How can I help you with your appointment?";
        }
        if (state.confirmationPending()) {
            return "Please reply **yes** to confirm or **no** to decline (or **cancel** to stop).";
        }
        if (state.pendingSuggestion() != null && state.pendingSuggestion().label() != null) {
            return "Would you like to go with **" + state.pendingSuggestion().label()
                    + "**? Reply **yes**, or name a different option (or **cancel** to stop).";
        }
        if (state.availableOptions() != null && !state.availableOptions().isEmpty()) {
            // Resume pe options state se dobara dikhao (tool re-run nahi) taaki user seedha pick kar sake.
            StringBuilder sb = new StringBuilder("Please pick one (reply with its letter, or **cancel** to stop):");
            List<InterpreterContext.OptionItem> opts = state.availableOptions();
            for (int i = 0; i < opts.size(); i++) {
                sb.append("\n**").append((char) ('A' + (i % 26))).append(".** ").append(opts.get(i).label());
            }
            return sb.toString();
        }
        return "Please reply to the last question, or type **cancel** to stop.";
    }

    private FlowExecutionResult pauseWithClarification(
            String sessionId,
            ResumedConversationState resumed,
            String message,
            String error
    ) {
        ConversationStateView state = resumed != null ? resumed.state() : null;
        boolean active = state != null && state.status() == FlowExecutionStatus.ACTIVE;
        return FlowExecutionResult.builder()
                .sessionId(sessionId)
                .reply(message)
                .intent(state != null ? state.activeIntent() : null)
                .currentStepId(state != null ? state.currentStepId() : null)
                .status(state != null ? state.status() : FlowExecutionStatus.IDLE)
                .waitingForInput(active && !state.confirmationPending())
                .waitingForConfirmation(active && state.confirmationPending())
                .availableOptions(state != null ? state.availableOptions() : List.of())
                .pendingSuggestion(state != null ? state.pendingSuggestion() : null)
                .toolExecutions(List.of())
                .tokenUsage(TokenUsage.none())
                .error(error)
                .build();
    }

    private FlowExecutionContext contextFrom(
            ConversationStateView state, FlowDefinition flow, FlowTurn turn, InterpretationResult interp) {
        return FlowExecutionContext.builder()
                .conversationId(state.conversationId())
                .userRef(turn.userRef())
                .activeIntent(state.activeIntent())
                .flowDefinition(flow)
                .currentStepId(state.currentStepId())
                .collectedSlots(state.collectedSlots())
                .stepOutputs(state.stepOutputs())
                .availableOptions(state.availableOptions())
                .selectedOption(state.selectedOption())
                .pendingSuggestion(state.pendingSuggestion())
                .confirmationPending(state.confirmationPending())
                .pendingConfirmation(state.pendingConfirmation())
                .interpretation(interp)
                .rawUserMessage(turn.userMessage())
                .hints(state.hints())
                .build();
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
