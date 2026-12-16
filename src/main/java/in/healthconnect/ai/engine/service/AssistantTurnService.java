package in.healthconnect.ai.engine.service;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.InterpreterDebugView;
import in.healthconnect.ai.engine.dto.InterpreterDebugView.SlotInfo;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.engine.flow.FlowExecutionEngine;
import in.healthconnect.ai.engine.flow.FlowExecutionResult;
import in.healthconnect.ai.engine.flow.FlowTurn;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.engine.interpreter.InterpreterContextBuilder;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter.OffFlowDecision;
import in.healthconnect.portal.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

// Ek chat turn ka poora orchestration: interpreter (Phase 1) + conversation state (Phase 2) + flow engine
// (Phase 3). Controller sirf HTTP handle karta hai, asli kaam yahan — isse controller patla aur testable rehta.
@Service
@RequiredArgsConstructor
public class AssistantTurnService {

    private static final Logger log = LoggerFactory.getLogger(AssistantTurnService.class);
    private static final int DEBUG_HISTORY_LIMIT = 6;
    private static final String GREETING_REPLY =
            "Hi! Welcome to HealthConnect. I can help you understand medical specialties and reports, "
                    + "or book an appointment. What can I do for you today?";

    private final InterpreterContextBuilder contextBuilder;
    private final MessageInterpreter messageInterpreter;
    private final OffFlowRouter offFlowRouter;
    private final ConversationStore conversationStore;
    private final AiConversationStateService stateService;
    private final FlowExecutionEngine flowExecutionEngine;
    private final CurrentUserProvider currentUserProvider;

    public AgentReply handle(String sessionId, String question) {
        String userRef = currentUserRef();
        log.info("[ASSISTANT] >>> HANDLE start session={} userRef={}", sessionId, userRef);
        AiConversation conversation = conversationStore.openOrStart(sessionId, userRef);
        conversationStore.nameIfAbsent(conversation.getId(), question);
        List<ChatTurn> recentTurns = loadRecentTurns(conversation, userRef);
        conversationStore.addUser(conversation.getId(), question);

        try {
            ResumedConversationState resumed = stateService.resume(conversation.getId(), userRef).orElse(null);
            logResumeState(conversation, resumed, recentTurns.size());

            if (isGreetingTurn(resumed, question)) {
                return greetingReply(conversation);
            }

            InterpreterContext context = contextBuilder.buildFromState(resumed, recentTurns);
            InterpretationOutcome outcome;
            // Koi flow active nahi -> off-flow router ek hi call me decide (chat reply ya intent start).
            // Flow active -> poora interpreter (booking flow bilkul waisa hi chalta hai).
            if (!isFlowActive(resumed)) {
                OffFlowDecision decision = offFlowRouter.route(context, recentTurns, question);
                if (decision.isChat()) {
                    return offFlowChatReply(conversation, decision);
                }
                outcome = startIntentOutcome(decision);
            } else {
                outcome = messageInterpreter.interpretDetailed(context, question);
            }

            FlowTurn turn = FlowTurn.builder()
                    .conversation(conversation).userRef(userRef).userMessage(question)
                    .resumed(resumed).recentHistory(recentTurns).outcome(outcome)
                    .build();
            return runEngineAndReply(turn, toDebugView(context, outcome));
        } catch (ResponseStatusException e) {
            log.warn("[ASSISTANT] flow execution error: {}", e.getReason());
            String safeMessage = "Sorry, your previous flow version is no longer available. Please start a new chat.";
            conversationStore.addAssistant(conversation.getId(), safeMessage, TokenUsage.none());
            return AgentReply.builder()
                    .sessionId(conversation.getSessionId()).reply(safeMessage)
                    .promptTokens(0).completionTokens(0).totalTokens(0)
                    .interpreterDebug(invalidDebugView(e.getReason() != null ? e.getReason() : "Flow state error"))
                    .build();
        }
    }

    private boolean isFlowActive(ResumedConversationState resumed) {
        return resumed != null && resumed.state() != null
                && resumed.state().status() == FlowExecutionStatus.ACTIVE;
    }

    // Pure greeting + koi active flow nahi -> LLM ki zarurat nahi, static se jawab (0 call).
    private boolean isGreetingTurn(ResumedConversationState resumed, String question) {
        return !isFlowActive(resumed) && TrivialMessages.isGreeting(question);
    }

    // Off-flow router ne intent detect kiya -> usse START_INTENT outcome banao taaki flow engine wahi
    // handle kare jaisa normal interpreter ke saath hota (booking flow ka same path).
    private InterpretationOutcome startIntentOutcome(OffFlowDecision decision) {
        InterpretationResult result = new InterpretationResult(
                InterpretationAction.START_INTENT, decision.intent(), null, null, null,
                decision.extractedSlots(), decision.mentions());
        return new InterpretationOutcome(result, true, null, decision.usage());
    }

    // Off-flow general chat: router ne hi reply bana diya -> seedha lauta do (koi doosra call nahi).
    private AgentReply offFlowChatReply(AiConversation conversation, OffFlowDecision decision) {
        TokenUsage usage = safeUsage(decision.usage());
        conversationStore.addAssistant(conversation.getId(), decision.reply(), usage);
        conversationStore.setStatus(conversation.getId(), "IDLE", null);
        log.info("[ASSISTANT] off-flow chat reply session={} tokens={} (1 LLM call)",
                conversation.getSessionId(), usage.total());
        return AgentReply.builder()
                .sessionId(conversation.getSessionId())
                .reply(decision.reply())
                .promptTokens(usage.prompt()).completionTokens(usage.completion()).totalTokens(usage.total())
                .interpreterDebug(new InterpreterDebugView(
                        InterpretationAction.ASK_QUESTION, null, Map.of(), Map.of(),
                        List.of(), List.of(), null, "VALID", null))
                .build();
    }

    // Flow engine chalao, usage jodo, state persist karo, aur AgentReply banao - active aur off-flow
    // intent-start dono isi shared tail se guzarte hain.
    private AgentReply runEngineAndReply(FlowTurn turn, InterpreterDebugView debugView) {
        FlowExecutionResult flowResult = flowExecutionEngine.process(turn);
        TokenUsage usage = safeUsage(turn.outcome().usage()).plus(safeUsage(flowResult.tokenUsage()));
        conversationStore.addAssistant(turn.conversationId(), flowResult.reply(), usage);
        conversationStore.setStatus(turn.conversationId(),
                flowResult.status() != null ? flowResult.status().name() : "ACTIVE", flowResult.intent());
        log.info("[ASSISTANT] <<< HANDLE done session={} status={} intent={} step={} tokens(t)={}",
                turn.sessionId(), flowResult.status(), flowResult.intent(), flowResult.currentStepId(), usage.total());
        return AgentReply.builder()
                .sessionId(turn.sessionId())
                .reply(flowResult.reply())
                .promptTokens(usage.prompt()).completionTokens(usage.completion()).totalTokens(usage.total())
                .interpreterDebug(debugView).flowExecution(flowResult.toView())
                .build();
    }

    private AgentReply greetingReply(AiConversation conversation) {
        conversationStore.addAssistant(conversation.getId(), GREETING_REPLY, TokenUsage.none());
        conversationStore.setStatus(conversation.getId(), "IDLE", null);
        log.info("[ASSISTANT] greeting short-circuit session={} (0 LLM calls)", conversation.getSessionId());
        return AgentReply.builder()
                .sessionId(conversation.getSessionId())
                .reply(GREETING_REPLY)
                .promptTokens(0).completionTokens(0).totalTokens(0)
                .build();
    }

    private void logResumeState(AiConversation conversation, ResumedConversationState resumed, int historyTurns) {
        if (resumed != null && resumed.state() != null) {
            log.info("[ASSISTANT] resumed convId={} session={} status={} intent={} step={}",
                    conversation.getId(), conversation.getSessionId(),
                    resumed.state().status(), resumed.state().activeIntent(), resumed.state().currentStepId());
        } else {
            log.info("[ASSISTANT] fresh/idle convId={} session={} historyTurns={}",
                    conversation.getId(), conversation.getSessionId(), historyTurns);
        }
    }

    private TokenUsage safeUsage(TokenUsage usage) {
        return usage != null ? usage : TokenUsage.none();
    }

    private String currentUserRef() {
        try {
            return String.valueOf(currentUserProvider.currentUser().getId());
        } catch (Exception e) {
            return null;
        }
    }

    private List<ChatTurn> loadRecentTurns(AiConversation conversation, String userRef) {
        if (conversation == null || userRef == null) {
            return List.of();
        }
        try {
            List<AiConversationMessage> history = conversationStore.displayMessages(conversation.getSessionId(), userRef);
            int from = Math.max(0, history.size() - DEBUG_HISTORY_LIMIT);
            return history.subList(from, history.size()).stream()
                    .map(message -> new ChatTurn(message.getRole(), message.getContent()))
                    .toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private InterpreterDebugView invalidDebugView(String error) {
        return new InterpreterDebugView(
                InterpretationAction.UNKNOWN, null, Map.of(), Map.of(),
                List.of(), List.of(), null, "INVALID", error);
    }

    private InterpreterDebugView toDebugView(InterpreterContext context, InterpretationOutcome outcome) {
        InterpretationResult result = outcome.result();
        List<String> allowedIntentNames = context.allowedIntents().stream().map(IntentInfo::name).toList();
        String targetIntent = result.intent() != null ? result.intent() : context.activeIntent();
        List<SlotInfo> declaredSlots = List.of();
        if (targetIntent != null && context.intentExtractableSlots().containsKey(targetIntent)) {
            declaredSlots = context.intentExtractableSlots().get(targetIntent).stream()
                    .map(slot -> new SlotInfo(slot.name(), slot.valueType() == null ? null : slot.valueType().name()))
                    .toList();
        }
        return new InterpreterDebugView(
                result.action(), result.intent(), result.extractedSlots(), result.mentions(),
                allowedIntentNames, declaredSlots, result.optionId(),
                outcome.valid() ? "VALID" : "INVALID", outcome.error());
    }
}
