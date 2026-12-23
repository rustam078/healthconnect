package in.healthconnect.ai.engine.controller;

import in.healthconnect.ai.conversation.controller.ConversationController;
import in.healthconnect.ai.conversation.service.ConversationStateJsonCodec;
import in.healthconnect.ai.conversation.service.ConversationStateMapper;
import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.entity.AiConversationState;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.entity.MessageRole;
import in.healthconnect.ai.conversation.repository.AiConversationRepository;
import in.healthconnect.ai.conversation.repository.AiConversationStateRepository;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.InterpreterDebugView.SlotInfo;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.FlowExecutionEngine;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.engine.flow.step.CollectStepExecutor;
import in.healthconnect.ai.engine.flow.step.ConfirmStepExecutor;
import in.healthconnect.ai.engine.flow.step.RespondStepExecutor;
import in.healthconnect.ai.engine.flow.OptionMatcher;
import in.healthconnect.ai.engine.flow.step.SelectOptionLoader;
import in.healthconnect.ai.engine.flow.step.SelectStepExecutor;
import in.healthconnect.ai.engine.flow.step.ToolStepExecutor;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationValidator;
import in.healthconnect.ai.engine.interpreter.InterpreterContextBuilder;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter;
import in.healthconnect.ai.engine.interpreter.OffFlowRouter;
import in.healthconnect.ai.engine.service.AiAgentService;
import in.healthconnect.ai.engine.service.AssistantTurnService;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import in.healthconnect.ai.support.DateResolver;
import in.healthconnect.ai.support.TimeResolver;
import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.portal.CurrentUserProvider;
import in.healthconnect.security.entity.User;
import in.healthconnect.wrapper.ApiResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AssistantControllerTest {

    private static class StubLlmService extends LlmService {
        private final AtomicReference<String> interpreterReply = new AtomicReference<>();
        final AtomicInteger callCount = new AtomicInteger(0);

        StubLlmService() {
            super(null);
        }

        void willReturn(String text) {
            interpreterReply.set(text);
        }

        @Override
        public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
            callCount.incrementAndGet();
            if (systemPrompt.contains("Choose the SINGLE best option")) {
                return new LlmResponse("Neurology", new TokenUsage(30, 5, 35));
            }
            if (systemPrompt.contains("hospital AI assistant")) {
                return new LlmResponse("The capital of India is New Delhi.", new TokenUsage(4, 7, 11));
            }
            return new LlmResponse(interpreterReply.get(), new TokenUsage(100, 20, 120));
        }
    }

    private static class StubCurrentUserProvider extends CurrentUserProvider {
        private final User user;

        StubCurrentUserProvider(int userId) {
            super(null, null);
            this.user = new User();
            this.user.setId(userId);
        }

        @Override
        public User currentUser() {
            return user;
        }
    }

    private static final String BOOK_FLOW_JSON = """
            {
              "intent": "BOOK_APPOINTMENT",
              "name": "Book Appointment",
              "version": 1,
              "steps": [
                {"id": "collect_reason", "type": "COLLECT", "slot": "appointmentReason", "valueType": "STRING", "prompt": "What is the reason?"},
                {"id": "find_specialties", "type": "TOOL", "tool": "list_specialties", "saveAs": "specialties"},
                {
                  "id": "select_specialty",
                  "type": "SELECT",
                  "mode": "SUGGEST",
                  "options": {"source": "STEP_OUTPUT", "step": "find_specialties"},
                  "recommendation": {"basedOn": ["appointmentReason"]},
                  "display": {"labelKey": "name", "valueKey": "id"},
                  "saveAs": "specialtyId"
                },
                {"id": "collect_date", "type": "COLLECT", "slot": "date", "valueType": "DATE", "prompt": "Which date?"}
              ]
            }
            """;

    private static class ControllerHarness {
        final Map<Integer, AiConversation> convs = new HashMap<>();
        final List<AiConversationMessage> messages = new ArrayList<>();
        final Map<Integer, AiConversationState> states = new HashMap<>();
        final Map<Integer, AiIntentFlow> flows = new HashMap<>();
        final AtomicInteger convSeq = new AtomicInteger(10);
        final AtomicInteger stateSeq = new AtomicInteger(100);
        final StubLlmService llm = new StubLlmService();
        final AiConversationStateService stateService;
        final AssistantController assistantController;
        final ConversationController conversationController;

        ControllerHarness() {
            AiIntent book = intent(1, "BOOK_APPOINTMENT", "Book an appointment", true);
            AiIntent myAppointments = intent(2, "MY_APPOINTMENTS", "View appointments", true);
            AiIntent general = intent(3, "GENERAL", "General chat", true);

            AiIntentFlow bookFlow = AiIntentFlow.builder()
                    .intent(book).active(true).flowDefinition(BOOK_FLOW_JSON).build();
            bookFlow.setId(101);
            flows.put(101, bookFlow);

            List<AiIntent> allIntents = List.of(book, myAppointments, general);

            AiIntentRepository intentRepo = (AiIntentRepository) Proxy.newProxyInstance(
                    AiIntentRepository.class.getClassLoader(),
                    new Class<?>[]{AiIntentRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findByEnabledTrueOrderByIdAsc" -> allIntents;
                        case "findByName" -> allIntents.stream()
                                .filter(i -> i.getName().equals(args[0])).findFirst();
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            AiIntentFlowRepository flowRepo = (AiIntentFlowRepository) Proxy.newProxyInstance(
                    AiIntentFlowRepository.class.getClassLoader(),
                    new Class<?>[]{AiIntentFlowRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(flows.get((Integer) args[0]));
                        case "findFirstByIntent_IdAndActiveTrueOrderByIdDesc" -> {
                            Integer intentId = (Integer) args[0];
                            yield flows.values().stream()
                                    .filter(f -> Boolean.TRUE.equals(f.getActive()))
                                    .filter(f -> f.getIntent() != null && intentId.equals(f.getIntent().getId()))
                                    .findFirst();
                        }
                        case "findByIntent_IdInAndActiveTrueOrderByIdDesc" -> {
                            @SuppressWarnings("unchecked")
                            Collection<Integer> ids = (Collection<Integer>) args[0];
                            yield flows.values().stream()
                                    .filter(f -> Boolean.TRUE.equals(f.getActive()))
                                    .filter(f -> f.getIntent() != null && ids.contains(f.getIntent().getId()))
                                    .toList();
                        }
                        case "findFirstByIntent_NameAndVersionOrderByIdDesc" -> Optional.empty();
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            AiConversationRepository convRepo = (AiConversationRepository) Proxy.newProxyInstance(
                    AiConversationRepository.class.getClassLoader(),
                    new Class<?>[]{AiConversationRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(convs.get((Integer) args[0]));
                        case "findBySessionId" -> convs.values().stream()
                                .filter(c -> c.getSessionId().equals(args[0])).findFirst();
                        case "save" -> {
                            AiConversation c = (AiConversation) args[0];
                            if (c.getId() == null) {
                                c.setId(convSeq.getAndIncrement());
                            }
                            convs.put(c.getId(), c);
                            yield c;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            AiConversationStateRepository stateRepo = (AiConversationStateRepository) Proxy.newProxyInstance(
                    AiConversationStateRepository.class.getClassLoader(),
                    new Class<?>[]{AiConversationStateRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findByConversationId" -> Optional.ofNullable(states.get((Integer) args[0]));
                        case "save" -> {
                            AiConversationState st = (AiConversationState) args[0];
                            if (st.getId() == null) {
                                st.setId(stateSeq.getAndIncrement());
                            }
                            states.put(st.getConversationId(), st);
                            yield st;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            JsonMapper mapper = JsonMapper.builder().build();
            FlowDefinitionValidator validator = new FlowDefinitionValidator(mapper);
            InterpreterContextBuilder contextBuilder = new InterpreterContextBuilder(intentRepo, flowRepo, validator);
            MessageInterpreter interpreter = new MessageInterpreter(llm, mapper, new InterpretationValidator());
            stateService = new AiConversationStateService(
                    convRepo, stateRepo, intentRepo, flowRepo, validator, new ConversationStateJsonCodec(mapper),
                    new ConversationStateMapper(new ConversationStateJsonCodec(mapper)));
            ConversationStore convStore = new ConversationStore(convRepo, null) {
                @Override
                public AiConversationMessage addUser(Integer conversationId, String content) {
                    AiConversationMessage m = AiConversationMessage.builder()
                            .conversationId(conversationId).role(MessageRole.USER).content(content).build();
                    messages.add(m);
                    return m;
                }

                @Override
                public AiConversationMessage addAssistant(Integer conversationId, String content, TokenUsage usage) {
                    AiConversationMessage m = AiConversationMessage.builder()
                            .conversationId(conversationId).role(MessageRole.ASSISTANT).content(content).build();
                    messages.add(m);
                    return m;
                }

                @Override
                public List<AiConversationMessage> displayMessages(String sessionId, String userRef) {
                    return messages.stream()
                            .filter(m -> m.getRole() == MessageRole.USER || m.getRole() == MessageRole.ASSISTANT)
                            .toList();
                }
            };

            ToolExecutionPort toolPort = (name, inputs, confirmed) ->
                    new ToolResult(true, List.of(Map.of("id", 3, "name", "Neurology")), "ok");

            FlowExecutionEngine engine = new FlowExecutionEngine(
                    stateService,
                    llm,
                    List.of(
                            new CollectStepExecutor(new DateResolver(), new TimeResolver()),
                            new SelectStepExecutor(llm,
                                    new OptionMatcher(new TimeResolver(), new DateResolver()), new SelectOptionLoader(new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools())),
                            new ToolStepExecutor(toolPort),
                            new ConfirmStepExecutor(),
                            new RespondStepExecutor()
                    ),
                    15
            );

            StubCurrentUserProvider userProvider = new StubCurrentUserProvider(42);
            OffFlowRouter offFlowRouter = new OffFlowRouter(llm, mapper);
            // Agent service tab tak call nahi hota jab tak koi intent AGENT-mode na ho (ye sab FLOW hain).
            AiAgentService agentService = new AiAgentService(null, null, null, null, null, null);
            AssistantTurnService turnService = new AssistantTurnService(
                    contextBuilder, interpreter, offFlowRouter, agentService, intentRepo,
                    convStore, stateService, engine, userProvider);
            assistantController = new AssistantController(null, turnService);
            conversationController = new ConversationController(convStore, stateService, userProvider);
        }

        private AiIntent intent(int id, String name, String desc, boolean enabled) {
            AiIntent i = new AiIntent();
            i.setId(id);
            i.setName(name);
            i.setDescription(desc);
            i.setEnabled(enabled);
            return i;
        }
    }

    @Test
    void runsPhase3FlowEngineFromStartToNextStepAndExposesFlowExecutionView() {
        ControllerHarness h = new ControllerHarness();
        h.llm.willReturn("""
                {
                  "action": "START_INTENT",
                  "intent": "BOOK_APPOINTMENT",
                  "slot": null,
                  "value": null,
                  "optionId": null,
                  "extractedSlots": {
                    "appointmentReason": "headache",
                    "date": "today"
                  }
                }
                """);

        ResponseEntity<ApiResponse<AgentReply>> resp = h.assistantController.handle(
                Map.of("question", "I have a headache and need an appointment today."), "sess-123");

        AgentReply body = resp.getBody().getData();
        assertThat(body.reply()).contains("Neurology");
        assertThat(body.promptTokens()).isEqualTo(130);
        assertThat(body.completionTokens()).isEqualTo(25);
        assertThat(body.totalTokens()).isEqualTo(155);
        assertThat(body.interpreterDebug().action()).isEqualTo(InterpretationAction.START_INTENT);
        assertThat(body.interpreterDebug().declaredSlots()).containsExactly(
                new SlotInfo("appointmentReason", "STRING"),
                new SlotInfo("date", "DATE")
        );
        assertThat(body.flowExecution()).isNotNull();
        assertThat(body.flowExecution().intent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(body.flowExecution().currentStepId()).isEqualTo("select_specialty");
        assertThat(body.flowExecution().status()).isEqualTo(FlowExecutionStatus.ACTIVE);
        assertThat(body.flowExecution().waitingForInput()).isTrue();
        assertThat(body.flowExecution().toolExecutions()).hasSize(1);

        // Turn 2: Accept suggestion -> advances past collect_date (already extracted!) -> completes 3-step test flow
        h.llm.willReturn("""
                {"action":"ACCEPT_SUGGESTION","intent":"BOOK_APPOINTMENT","slot":null,"value":null,"optionId":"3","extractedSlots":{}}
                """);
        ResponseEntity<ApiResponse<AgentReply>> turn2 = h.assistantController.handle(
                Map.of("question", "Yes"), "sess-123");
        assertThat(turn2.getBody().getData().promptTokens()).isEqualTo(100);
        assertThat(turn2.getBody().getData().completionTokens()).isEqualTo(20);
        assertThat(turn2.getBody().getData().totalTokens()).isEqualTo(120);
        assertThat(turn2.getBody().getData().flowExecution().completed()).isTrue();
        assertThat(turn2.getBody().getData().flowExecution().status()).isEqualTo(FlowExecutionStatus.COMPLETED);

        ConversationStateView savedState = h.conversationController.state("sess-123").getBody().getData();
        assertThat(savedState.status()).isEqualTo(FlowExecutionStatus.COMPLETED);
        assertThat(savedState.collectedSlots().get("specialtyId")).isEqualTo(3);
    }

    @Test
    void offFlowGeneralChatAnswersInOneCall() {
        ControllerHarness h = new ControllerHarness();
        // Off-flow router format: intent null => seedha chat reply.
        h.llm.willReturn("{\"intent\":null,\"reply\":\"The capital of India is New Delhi.\"}");

        ResponseEntity<ApiResponse<AgentReply>> resp = h.assistantController.handle(
                Map.of("question", "What is the capital of India?"), "sess-general");
        AgentReply body = resp.getBody().getData();
        assertThat(body.reply()).contains("New Delhi");
        assertThat(body.interpreterDebug().action()).isEqualTo(InterpretationAction.ASK_QUESTION);
        assertThat(body.flowExecution()).isNull();              // chat reply - koi flow nahi
        assertThat(h.llm.callCount.get()).isEqualTo(1);         // 2 call ki jagah ab 1
    }

    @Test
    void offFlowRouterStartsBookingIntentFromOneCall() {
        ControllerHarness h = new ControllerHarness();
        h.llm.willReturn("{\"intent\":\"BOOK_APPOINTMENT\",\"extractedSlots\":{}}");

        ResponseEntity<ApiResponse<AgentReply>> resp = h.assistantController.handle(
                Map.of("question", "I need to book an appointment"), "sess-book");
        AgentReply body = resp.getBody().getData();
        assertThat(body.interpreterDebug().action()).isEqualTo(InterpretationAction.START_INTENT);
        assertThat(body.flowExecution()).isNotNull();
        assertThat(body.flowExecution().intent()).isEqualTo("BOOK_APPOINTMENT");
    }

    @Test
    void greetingShortCircuitsWithoutAnyLlmCall() {
        ControllerHarness h = new ControllerHarness();
        ResponseEntity<ApiResponse<AgentReply>> resp = h.assistantController.handle(
                Map.of("question", "Hi"), "sess-greet");
        AgentReply body = resp.getBody().getData();
        assertThat(body.reply()).contains("HealthConnect");
        assertThat(body.interpreterDebug()).isNull();
        assertThat(body.totalTokens()).isZero();
        assertThat(h.llm.callCount.get()).isZero();
    }
}
