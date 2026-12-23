package in.healthconnect.ai.engine.service;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.AiConversationStateService.PausedFlow;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.dto.AgentScope;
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
import in.healthconnect.ai.engine.interpreter.ExitPhrase;
import in.healthconnect.ai.engine.interpreter.ResumePhrase;
import in.healthconnect.ai.engine.interpreter.InterpreterContextBuilder;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter.OffFlowDecision;
import in.healthconnect.ai.intent.entity.AgentMode;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.repository.AiIntentRepository;

import java.util.Arrays;
import in.healthconnect.portal.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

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
    private final AiAgentService aiAgentService;
    private final AiIntentRepository intentRepository;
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

            // Ek AGENT intent pehle se active ho -> follow-up seedha agent ko. Agent handoff maange to null
            // milta -> state clear ho chuka, dobara resume karke is turn ko normal off-flow path chalata.
            AiIntent agentIntent = activeAgentIntent(resumed);
            if (agentIntent != null) {
                AgentReply agentReply = runActiveAgentTurn(conversation, agentIntent, recentTurns, question);
                if (agentReply != null) {
                    return agentReply;
                }
                resumed = stateService.resume(conversation.getId(), userRef).orElse(null);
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
                // AGENT-mode intent -> uske scoped tools ke saath agent chalaao (FLOW -> neeche engine).
                AgentReply agentReply = tryAgentIntent(conversation, recentTurns, question, decision.intent());
                if (agentReply != null) {
                    return agentReply;
                }
                outcome = startIntentOutcome(decision);
            } else {
                outcome = messageInterpreter.interpretDetailed(context, question);
                // Chalu booking ke beech user AGENT intent maange -> booking pause, agent chalao.
                AgentReply handoff = tryFlowToAgentHandoff(conversation, recentTurns, question, outcome);
                if (handoff != null) {
                    return handoff;
                }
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

    // Router ne naya AGENT-mode intent detect kiya -> state me "agent active" mark karo + agent chalaao.
    // FLOW intent ho to null (neeche flow engine handle karta).
    private AgentReply tryAgentIntent(AiConversation conversation, List<ChatTurn> recentTurns, String question, String intentName) {
        AiIntent intent = (intentName == null) ? null : intentRepository.findByName(intentName).orElse(null);
        if (intent == null || intent.getMode() != AgentMode.AGENT) {
            return null;
        }
        log.info("[ASSISTANT] intent={} mode=AGENT -> agent service", intentName);
        stateService.startAgent(conversation.getId(), conversation.getUserRef(), intentName);
        return runAgent(conversation, recentTurns, question, intent);
    }

    // Agar is conversation me koi AGENT-mode intent pehle se active hai to wahi intent lauta do; warna null
    // (FLOW active ya kuch active nahi -> normal interpreter/flow path).
    private AiIntent activeAgentIntent(ResumedConversationState resumed) {
        if (!isFlowActive(resumed)) {
            return null;
        }
        String intentName = resumed.state().activeIntent();
        AiIntent intent = (intentName == null) ? null : intentRepository.findByName(intentName).orElse(null);
        return (intent != null && intent.getMode() == AgentMode.AGENT) ? intent : null;
    }

    // Active agent ka ek turn: wapas/exit pe resume-ya-exit, handoff pe null (state clear), warna agent ka
    // jawab + (agar koi booking paused hai to) uska reminder footer taaki user bhoole na.
    private AgentReply runActiveAgentTurn(AiConversation conversation, AiIntent intent,
                                          List<ChatTurn> recentTurns, String question) {
        Integer convId = conversation.getId();
        String userRef = conversation.getUserRef();
        Optional<PausedFlow> paused = stateService.peekPausedFlow(convId, userRef);

        // "bas/thanks" (exit) ya paused hone par "continue/wapas" -> wapas booking pe (ya agent band).
        if (ExitPhrase.isExit(question) || (paused.isPresent() && ResumePhrase.isResume(question))) {
            if (paused.isPresent()) {
                return resumeFlowReply(conversation, stateService.resumePausedFlow(convId, userRef));
            }
            stateService.completeFlow(convId, userRef);
            return agentExitReply(conversation);
        }

        log.info("[ASSISTANT] intent={} AGENT active -> continue agent", intent.getName());
        AgentReply reply = runAgent(conversation, recentTurns, question, intent);
        if (reply.handoffIntent() != null) {
            // Handoff target wahi intent ho jo pehle se paused hai -> naya start nahi, use RESUME karo
            // (e.g. "continue kro aur book kro" -> agent BOOK_APPOINTMENT maangta par booking already paused).
            if (paused.isPresent() && paused.get().activeIntent().equalsIgnoreCase(reply.handoffIntent())) {
                log.info("[ASSISTANT] handoff -> {} same as paused -> resume", reply.handoffIntent());
                return resumeFlowReply(conversation, stateService.resumePausedFlow(convId, userRef));
            }
            // Warna agent band, is turn ko off-flow path naye intent pe le jaayega.
            log.info("[ASSISTANT] agent handoff -> {}, clearing agent", reply.handoffIntent());
            stateService.completeFlow(convId, userRef);
            return null;
        }
        // Booking abhi paused hai -> har reply ke neeche chhota reminder (agent "aware" lagta hai).
        if (paused.isPresent() && reply.reply() != null && !reply.reply().isBlank()) {
            return reply.toBuilder().reply(reply.reply() + pausedReminder(paused.get())).build();
        }
        return reply;
    }

    // Paused booking ke liye ek-line reminder: kya adhoora hai + kaise wapas aayein.
    private String pausedReminder(PausedFlow paused) {
        String what = "BOOK_APPOINTMENT".equalsIgnoreCase(paused.activeIntent())
                ? "appointment booking" : "pichhla request";
        String stage = paused.confirmationPending() ? "confirm hona baaki hai" : "poora hona baaki hai";
        return "\n\n---\n⏳ _Reminder: aapki **" + what + "** abhi " + stage
                + ". Wapas jaane ke liye **continue** ya **bas** likhein._";
    }

    // Active booking FLOW ke beech interpreter ne AGENT intent pe switch maanga -> booking snapshot me
    // rakho (pause) aur agent chalao. FLOW target ya koi switch nahi -> null (normal engine path).
    private AgentReply tryFlowToAgentHandoff(AiConversation conversation, List<ChatTurn> recentTurns,
                                             String question, InterpretationOutcome outcome) {
        InterpretationResult result = (outcome == null) ? null : outcome.result();
        if (result == null || result.action() != InterpretationAction.SWITCH_INTENT) {
            return null;
        }
        AiIntent intent = (result.intent() == null) ? null : intentRepository.findByName(result.intent()).orElse(null);
        if (intent == null || intent.getMode() != AgentMode.AGENT) {
            return null;
        }
        log.info("[ASSISTANT] FLOW -> AGENT handoff, pausing booking, target={}", result.intent());
        stateService.pauseForAgent(conversation.getId(), conversation.getUserRef(), result.intent());
        return runAgent(conversation, recentTurns, question, intent);
    }

    // Paused booking wapas chalu -> engine se re-prompt (options/confirm dobara dikha ke).
    private AgentReply resumeFlowReply(AiConversation conversation, ConversationStateView restored) {
        log.info("[ASSISTANT] resume paused flow intent={} step={}", restored.activeIntent(), restored.currentStepId());
        FlowExecutionResult result = flowExecutionEngine.repromptAfterResume(conversation.getSessionId(), restored);
        return flowResultReply(conversation, result, null, TokenUsage.none());
    }

    private AgentReply runAgent(AiConversation conversation, List<ChatTurn> recentTurns, String question, AiIntent intent) {
        AgentScope scope = new AgentScope(
                intent.getAgentPrompt(), toolList(intent.getAgentTools()), handoffIntents(intent.getName()));
        return aiAgentService.runTurn(conversation, recentTurns, question, scope);
    }

    // Dusre enabled intents (current aur GENERAL chhod ke) jin pe agent kaam na kar sakne par switch kar sake.
    private String handoffIntents(String currentIntent) {
        return intentRepository.findByEnabledTrueOrderByIdAsc().stream()
                .filter(i -> !i.getName().equalsIgnoreCase(currentIntent))
                .filter(i -> !"GENERAL".equalsIgnoreCase(i.getName()))
                .map(i -> "- " + i.getName() + ": " + i.getDescription())
                .collect(Collectors.joining("\n"));
    }

    // User ne "bas/done/thanks" bola -> agent band, chhota static jawab (koi LLM call nahi).
    private AgentReply agentExitReply(AiConversation conversation) {
        String reply = "Theek hai! Aur kuch chahiye to batayein. 😊";
        conversationStore.addAssistant(conversation.getId(), reply, TokenUsage.none());
        conversationStore.setStatus(conversation.getId(), "COMPLETED", null);
        log.info("[ASSISTANT] agent exit session={} (0 LLM calls)", conversation.getSessionId());
        return AgentReply.builder()
                .sessionId(conversation.getSessionId()).reply(reply)
                .promptTokens(0).completionTokens(0).totalTokens(0)
                .build();
    }

    // "list_appointments, get_consultation" -> [list_appointments, get_consultation].
    private List<String> toolList(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isBlank()).toList();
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
        return flowResultReply(turn.conversation(), flowResult, debugView, safeUsage(turn.outcome().usage()));
    }

    // FlowExecutionResult ko persist karke AgentReply banao - engine-run aur resume-reprompt dono isse.
    private AgentReply flowResultReply(AiConversation conversation, FlowExecutionResult flowResult,
                                       InterpreterDebugView debugView, TokenUsage priorUsage) {
        TokenUsage usage = safeUsage(priorUsage).plus(safeUsage(flowResult.tokenUsage()));
        conversationStore.addAssistant(conversation.getId(), flowResult.reply(), usage);
        conversationStore.setStatus(conversation.getId(),
                flowResult.status() != null ? flowResult.status().name() : "ACTIVE", flowResult.intent());
        log.info("[ASSISTANT] <<< HANDLE done session={} status={} intent={} step={} tokens(t)={}",
                conversation.getSessionId(), flowResult.status(), flowResult.intent(), flowResult.currentStepId(), usage.total());
        return AgentReply.builder()
                .sessionId(conversation.getSessionId())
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
