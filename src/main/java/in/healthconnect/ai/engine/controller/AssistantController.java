package in.healthconnect.ai.engine.controller;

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
import in.healthconnect.ai.engine.flow.FlowExecutionEngine;
import in.healthconnect.ai.engine.flow.FlowExecutionResult;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.engine.interpreter.InterpreterContextBuilder;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.service.AiAgentService;
import in.healthconnect.ai.tool.dto.ToolCallRequest;
import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import in.healthconnect.portal.CurrentUserProvider;
import in.healthconnect.wrapper.ApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

// Assistant endpoints: /tool (run one tool), /handle (orchestrates Phase 1 MessageInterpreter +
// Phase 2 AiConversationState + Phase 3 FlowExecutionEngine). Falls back to AiAgentService only
// when the flow engine is not wired in unit/legacy contexts.
@RestController
@RequestMapping("/api/v1/assistant")
public class AssistantController {

    private static final Logger log = LoggerFactory.getLogger(AssistantController.class);
    private static final int DEBUG_HISTORY_LIMIT = 6;

    private final ToolExecutor toolExecutor;
    private final AiAgentService agent;
    private final InterpreterContextBuilder contextBuilder;
    private final MessageInterpreter messageInterpreter;
    private final ConversationStore conversationStore;
    private final AiConversationStateService stateService;
    private final FlowExecutionEngine flowExecutionEngine;
    private final CurrentUserProvider currentUserProvider;

    public AssistantController(ToolExecutor toolExecutor, AiAgentService agent) {
        this(toolExecutor, agent, null, null, null, null, null, null);
    }

    public AssistantController(
            ToolExecutor toolExecutor,
            AiAgentService agent,
            InterpreterContextBuilder contextBuilder,
            MessageInterpreter messageInterpreter,
            ConversationStore conversationStore,
            AiConversationStateService stateService,
            CurrentUserProvider currentUserProvider
    ) {
        this(toolExecutor, agent, contextBuilder, messageInterpreter, conversationStore, stateService, null, currentUserProvider);
    }

    @Autowired
    public AssistantController(
            ToolExecutor toolExecutor,
            AiAgentService agent,
            InterpreterContextBuilder contextBuilder,
            MessageInterpreter messageInterpreter,
            ConversationStore conversationStore,
            AiConversationStateService stateService,
            FlowExecutionEngine flowExecutionEngine,
            CurrentUserProvider currentUserProvider
    ) {
        this.toolExecutor = toolExecutor;
        this.agent = agent;
        this.contextBuilder = contextBuilder;
        this.messageInterpreter = messageInterpreter;
        this.conversationStore = conversationStore;
        this.stateService = stateService;
        this.flowExecutionEngine = flowExecutionEngine;
        this.currentUserProvider = currentUserProvider;
    }

    @PostMapping("/handle")
    public ResponseEntity<ApiResponse<AgentReply>> handle(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Ai-Session-Id", required = false) String sessionId) {
        String question = body == null ? "" : body.getOrDefault("question", "");
        String userRef = currentUserRef();

        if (flowExecutionEngine != null && conversationStore != null && contextBuilder != null
                && messageInterpreter != null && userRef != null) {
            AgentReply reply = handleWithFlowEngine(sessionId, userRef, question);
            return ResponseEntity.ok(ApiResponse.success(reply, "ok"));
        }

        // Fallback for legacy/minimal constructor invocations
        AiConversation conversation = openOwnedConversation(sessionId, userRef);
        String effectiveSessionId = conversation != null ? conversation.getSessionId() : sessionId;
        InterpreterDebugView debugView = evaluateDiagnosticOnly(conversation, userRef, question);
        AgentReply reply = agent.handle(effectiveSessionId, question);
        return ResponseEntity.ok(ApiResponse.success(reply.withInterpreterDebug(debugView), "ok"));
    }

    @PostMapping("/tool")
    public ResponseEntity<ApiResponse<ToolResult>> tool(@RequestBody ToolCallRequest request) {
        ToolResult result = toolExecutor.execute(request.name(), request.params());
        return ResponseEntity.ok(ApiResponse.success(result, result.ok() ? "ok" : result.message()));
    }

    private AgentReply handleWithFlowEngine(String sessionId, String userRef, String question) {
        log.info("[ASSISTANT] >>> HANDLE start session={} userRef={}", sessionId, userRef);
        AiConversation conversation = conversationStore.openOrStart(sessionId, userRef);
        conversationStore.nameIfAbsent(conversation.getId(), question);
        List<ChatTurn> recentTurns = loadRecentTurns(conversation, userRef);
        conversationStore.addUser(conversation.getId(), question);

        try {
            ResumedConversationState resumed = stateService != null
                    ? stateService.resume(conversation.getId(), userRef).orElse(null)
                    : null;
            if (resumed != null && resumed.state() != null) {
                log.info("[ASSISTANT] resumed convId={} session={} status={} intent={} flowV={} step={}",
                        conversation.getId(), conversation.getSessionId(),
                        resumed.state().status(), resumed.state().activeIntent(),
                        resumed.state().flowVersion(), resumed.state().currentStepId());
            } else {
                log.info("[ASSISTANT] fresh/idle convId={} session={} historyTurns={}",
                        conversation.getId(), conversation.getSessionId(), recentTurns.size());
            }

            InterpreterContext context = contextBuilder.buildFromState(resumed, recentTurns);
            InterpretationOutcome outcome = messageInterpreter.interpretDetailed(context, question);
            InterpreterDebugView debugView = toDebugView(context, outcome);
            log.info("[ASSISTANT] interpreted session={} valid={} action={} intent={} slot={} optionId={} extractedKeys={} error={}",
                    conversation.getSessionId(), outcome.valid(),
                    outcome.result().action(), outcome.result().intent(),
                    outcome.result().slot(), outcome.result().optionId(),
                    outcome.result().extractedSlots().keySet(), outcome.error());

            FlowExecutionResult flowResult = flowExecutionEngine.process(
                    conversation, userRef, question, resumed, recentTurns, outcome);

            TokenUsage interpreterUsage = outcome.usage() != null ? outcome.usage() : TokenUsage.none();
            TokenUsage flowUsage = flowResult.tokenUsage() != null ? flowResult.tokenUsage() : TokenUsage.none();
            TokenUsage usage = interpreterUsage.plus(flowUsage);
            conversationStore.addAssistant(conversation.getId(), flowResult.reply(), usage);
            conversationStore.setStatus(
                    conversation.getId(),
                    flowResult.status() != null ? flowResult.status().name() : "ACTIVE",
                    flowResult.intent()
            );

            log.info("[ASSISTANT] <<< HANDLE done session={} status={} intent={} step={} waitInput={} waitConfirm={} completed={} tools={} tokens(p/c/t)={}/{}/{}",
                    conversation.getSessionId(), flowResult.status(), flowResult.intent(),
                    flowResult.currentStepId(), flowResult.waitingForInput(),
                    flowResult.waitingForConfirmation(), flowResult.completed(),
                    flowResult.toolExecutions().size(),
                    usage.prompt(), usage.completion(), usage.total());

            return new AgentReply(
                    conversation.getSessionId(),
                    flowResult.reply(),
                    usage.prompt(),
                    usage.completion(),
                    usage.total(),
                    debugView,
                    flowResult.toView()
            );
        } catch (ResponseStatusException e) {
            log.warn("[ASSISTANT] flow execution error: {}", e.getReason());
            String safeMessage = "Sorry, your previous flow version is no longer available. Please start a new chat.";
            conversationStore.addAssistant(conversation.getId(), safeMessage, TokenUsage.none());
            return new AgentReply(
                    conversation.getSessionId(),
                    safeMessage,
                    0, 0, 0,
                    invalidDebugView(e.getReason() != null ? e.getReason() : "Flow state error"),
                    null
            );
        }
    }

    private AiConversation openOwnedConversation(String sessionId, String userRef) {
        if (conversationStore == null || userRef == null) {
            return null;
        }
        try {
            return conversationStore.openOrStart(sessionId, userRef);
        } catch (Exception e) {
            log.warn("[ASSISTANT] failed to open conversation: {}", e.getMessage());
            return null;
        }
    }

    private InterpreterDebugView evaluateDiagnosticOnly(AiConversation conversation, String userRef, String question) {
        if (contextBuilder == null || messageInterpreter == null) {
            return null;
        }
        try {
            List<ChatTurn> recentTurns = loadRecentTurns(conversation, userRef);
            ResumedConversationState resumed = (conversation != null && stateService != null && userRef != null)
                    ? stateService.resume(conversation.getId(), userRef).orElse(null)
                    : null;
            InterpreterContext context = contextBuilder.buildFromState(resumed, recentTurns);
            InterpretationOutcome outcome = messageInterpreter.interpretDetailed(context, question);
            return toDebugView(context, outcome);
        } catch (Exception e) {
            return invalidDebugView("Interpreter evaluation unavailable");
        }
    }

    private String currentUserRef() {
        if (currentUserProvider == null) {
            return null;
        }
        try {
            return String.valueOf(currentUserProvider.currentUser().getId());
        } catch (Exception e) {
            return null;
        }
    }

    private List<ChatTurn> loadRecentTurns(AiConversation ownedConv, String userRef) {
        if (ownedConv == null || conversationStore == null || userRef == null) {
            return List.of();
        }
        try {
            List<AiConversationMessage> history = conversationStore.displayMessages(ownedConv.getSessionId(), userRef);
            int from = Math.max(0, history.size() - DEBUG_HISTORY_LIMIT);
            return history.subList(from, history.size()).stream()
                    .map(m -> new ChatTurn(m.getRole(), m.getContent()))
                    .toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private InterpreterDebugView invalidDebugView(String error) {
        return new InterpreterDebugView(
                InterpretationAction.UNKNOWN,
                null,
                Map.of(),
                Map.of(),
                List.of(),
                List.of(),
                null,
                "INVALID",
                error
        );
    }

    private InterpreterDebugView toDebugView(InterpreterContext context, InterpretationOutcome outcome) {
        InterpretationResult result = outcome.result();
        List<String> allowedIntentNames = context.allowedIntents().stream()
                .map(IntentInfo::name)
                .toList();
        String targetIntent = result.intent() != null ? result.intent() : context.activeIntent();
        List<SlotInfo> declaredSlots = List.of();
        if (targetIntent != null && context.intentExtractableSlots().containsKey(targetIntent)) {
            List<SlotDefinition> defs = context.intentExtractableSlots().get(targetIntent);
            declaredSlots = defs.stream()
                    .map(d -> new SlotInfo(d.name(), d.valueType() == null ? null : d.valueType().name()))
                    .toList();
        }
        return new InterpreterDebugView(
                result.action(),
                result.intent(),
                result.extractedSlots(),
                result.mentions(),
                allowedIntentNames,
                declaredSlots,
                result.optionId(),
                outcome.valid() ? "VALID" : "INVALID",
                outcome.error()
        );
    }
}
