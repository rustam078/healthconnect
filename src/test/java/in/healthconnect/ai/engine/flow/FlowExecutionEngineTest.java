package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationState;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.repository.AiConversationRepository;
import in.healthconnect.ai.conversation.repository.AiConversationStateRepository;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.step.CollectStepExecutor;
import in.healthconnect.ai.engine.flow.step.ConfirmStepExecutor;
import in.healthconnect.ai.engine.flow.step.RespondStepExecutor;
import in.healthconnect.ai.engine.flow.OptionMatcher;
import in.healthconnect.ai.engine.flow.step.SelectStepExecutor;
import in.healthconnect.ai.engine.flow.step.ToolStepExecutor;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import in.healthconnect.ai.support.DateResolver;
import in.healthconnect.ai.support.TimeResolver;
import in.healthconnect.ai.tool.dto.ToolResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class FlowExecutionEngineTest {

    // Exact 9-step BOOK_APPOINTMENT flow matching AiIntentFlowDataInitializer
    private static final String BOOK_APPOINTMENT_JSON = """
            {
              "intent": "BOOK_APPOINTMENT",
              "name": "Book Appointment",
              "version": 1,
              "steps": [
                {
                  "id": "collect_appointment_reason",
                  "type": "COLLECT",
                  "slot": "appointmentReason",
                  "valueType": "STRING",
                  "required": true,
                  "prompt": "Please describe your health problem or the reason for your consultation."
                },
                {
                  "id": "find_specialties",
                  "type": "TOOL",
                  "tool": "list_specialties",
                  "saveAs": "specialties"
                },
                {
                  "id": "select_specialty",
                  "type": "SELECT",
                  "mode": "SUGGEST",
                  "options": { "source": "STEP_OUTPUT", "step": "find_specialties" },
                  "recommendation": { "basedOn": ["appointmentReason"] },
                  "display": { "labelKey": "name", "valueKey": "id" },
                  "saveAs": "specialtyId",
                  "required": true
                },
                {
                  "id": "collect_date",
                  "type": "COLLECT",
                  "slot": "date",
                  "valueType": "DATE",
                  "required": true,
                  "prompt": "Which date would you prefer for your appointment?"
                },
                {
                  "id": "find_doctors",
                  "type": "TOOL",
                  "tool": "find_available_doctors",
                  "inputs": {
                    "specialtyId": { "source": "SLOT", "key": "specialtyId" },
                    "date": { "source": "SLOT", "key": "date" }
                  },
                  "saveAs": "doctors"
                },
                {
                  "id": "select_doctor",
                  "type": "SELECT",
                  "mode": "CHOOSE",
                  "options": { "source": "STEP_OUTPUT", "step": "find_doctors", "path": "doctors" },
                  "display": { "labelKey": "name", "valueKey": "doctorId" },
                  "saveAs": "doctorId",
                  "required": true
                },
                {
                  "id": "select_time",
                  "type": "SELECT",
                  "mode": "CHOOSE",
                  "options": { "source": "STEP_OUTPUT", "step": "find_doctors", "path": "doctors" },
                  "filter": { "field": "doctorId", "equals": { "source": "SLOT", "key": "doctorId" } },
                  "childrenPath": "slots",
                  "saveAs": "startTime",
                  "required": true
                },
                {
                  "id": "confirm_appointment",
                  "type": "CONFIRM",
                  "message": "Please confirm your appointment details before booking.",
                  "summary": ["specialtyId", "date", "doctorId", "startTime", "appointmentReason"]
                },
                {
                  "id": "book_appointment",
                  "type": "TOOL",
                  "tool": "book_appointment",
                  "requiresConfirmation": true,
                  "inputs": {
                    "doctorId": { "source": "SLOT", "key": "doctorId" },
                    "date": { "source": "SLOT", "key": "date" },
                    "startTime": { "source": "SLOT", "key": "startTime" },
                    "reason": { "source": "SLOT", "key": "appointmentReason" }
                  },
                  "saveAs": "booking"
                },
                {
                  "id": "booking_success",
                  "type": "RESPOND",
                  "message": "Your appointment has been successfully booked for {{date}} at {{startTime}}."
                }
              ]
            }
            """;

    private static final String CANCEL_FLOW_JSON = """
            {
              "intent": "CANCEL_APPOINTMENT",
              "name": "Cancel Appointment",
              "version": 1,
              "steps": [
                {"id": "collect_appt", "type": "COLLECT", "slot": "appointmentId", "valueType": "INTEGER", "prompt": "Which appointment ID?"},
                {"id": "cancel_done", "type": "RESPOND", "message": "Cancelled {{appointmentId}}."}
              ]
            }
            """;

    private static class EngineHarness {
        final Map<Integer, AiConversation> conversations = new HashMap<>();
        final Map<Integer, AiConversationState> states = new HashMap<>();
        final Map<String, AiIntent> intents = new HashMap<>();
        final Map<Integer, AiIntentFlow> flows = new HashMap<>();
        final AtomicInteger stateSeq = new AtomicInteger(100);
        final List<String> toolCallLog = new ArrayList<>();
        final JsonMapper mapper = JsonMapper.builder().build();
        final AiConversationStateService stateService;
        final FlowExecutionEngine engine;
        boolean failBookingTool = false;

        // Ek turn chalane ka shortcut: engine ke FlowTurn ko builder se banata hai (test ke liye readable).
        FlowExecutionResult run(String message, ResumedConversationState resumed, InterpretationOutcome outcome) {
            return engine.process(FlowTurn.builder()
                    .conversation(conversations.get(1)).userRef("patient-1").userMessage(message)
                    .resumed(resumed).recentHistory(List.of()).outcome(outcome).build());
        }

        EngineHarness() {
            this(15);
        }

        EngineHarness(int maxTransitions) {
            AiConversationRepository convRepo = (AiConversationRepository) Proxy.newProxyInstance(
                    AiConversationRepository.class.getClassLoader(),
                    new Class<?>[]{AiConversationRepository.class},
                    (proxy, method, args) -> "findById".equals(method.getName())
                            ? Optional.ofNullable(conversations.get((Integer) args[0]))
                            : Optional.empty()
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
            AiIntentRepository intentRepo = (AiIntentRepository) Proxy.newProxyInstance(
                    AiIntentRepository.class.getClassLoader(),
                    new Class<?>[]{AiIntentRepository.class},
                    (proxy, method, args) -> "findByName".equals(method.getName())
                            ? Optional.ofNullable(intents.get((String) args[0]))
                            : List.of()
            );
            AiIntentFlowRepository flowRepo = (AiIntentFlowRepository) Proxy.newProxyInstance(
                    AiIntentFlowRepository.class.getClassLoader(),
                    new Class<?>[]{AiIntentFlowRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(flows.get((Integer) args[0]));
                        case "findFirstByIntent_IdAndActiveTrueOrderByVersionDesc" -> {
                            Integer id = (Integer) args[0];
                            yield flows.values().stream()
                                    .filter(f -> Boolean.TRUE.equals(f.getActive()))
                                    .filter(f -> f.getIntent() != null && id.equals(f.getIntent().getId()))
                                    .max(Comparator.comparing(AiIntentFlow::getVersion));
                        }
                        case "findFirstByIntent_NameAndVersionOrderByIdDesc" -> {
                            String name = (String) args[0];
                            Integer ver = (Integer) args[1];
                            yield flows.values().stream()
                                    .filter(f -> f.getIntent() != null && name.equalsIgnoreCase(f.getIntent().getName()))
                                    .filter(f -> ver.equals(f.getVersion()))
                                    .max(Comparator.comparing(AiIntentFlow::getId));
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            stateService = new AiConversationStateService(
                    convRepo, stateRepo, intentRepo, flowRepo, new FlowDefinitionValidator(mapper), mapper);

            LlmService stubLlm = new LlmService(null) {
                @Override
                public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                    if (systemPrompt.contains("Choose the SINGLE best option")) {
                        return new LlmResponse("Neurology", TokenUsage.none());
                    }
                    return new LlmResponse("Hospital visiting hours are 9 AM to 7 PM.", new TokenUsage(5, 8, 13));
                }
            };

            ToolExecutionPort toolPort = (toolName, inputs, confirmed) -> {
                toolCallLog.add(toolName + ":confirmed=" + confirmed + ":inputs=" + inputs);
                return switch (toolName) {
                    case "list_specialties" -> new ToolResult(true, List.of(
                            Map.of("id", 3, "name", "Neurology"),
                            Map.of("id", 5, "name", "Cardiology")
                    ), "ok");
                    case "find_available_doctors" -> new ToolResult(true, List.of(
                            Map.of("doctorId", 15, "name", "Dr. Rao", "slots", List.of("10:00", "10:30")),
                            Map.of("doctorId", 16, "name", "Dr. Nair", "slots", List.of("11:00"))
                    ), "ok");
                    case "book_appointment" -> {
                        if (failBookingTool) {
                            yield new ToolResult(false, null, "slot already booked");
                        }
                        yield new ToolResult(true, Map.of("id", 901, "status", "BOOKED"), "ok");
                    }
                    default -> new ToolResult(false, null, "unknown tool");
                };
            };

            engine = new FlowExecutionEngine(
                    stateService,
                    stubLlm,
                    List.of(
                            new CollectStepExecutor(new DateResolver(), new TimeResolver()),
                            new SelectStepExecutor(stubLlm,
                                    new OptionMatcher(new TimeResolver(), new DateResolver())),
                            new ToolStepExecutor(toolPort),
                            new ConfirmStepExecutor(),
                            new RespondStepExecutor()
                    ),
                    maxTransitions
            );
        }

        AiConversation seedDefaults() {
            AiConversation conv = AiConversation.builder().sessionId("sess-book").userRef("patient-1").status("ACTIVE").build();
            conv.setId(1);
            conversations.put(1, conv);

            AiIntent book = new AiIntent();
            book.setId(1);
            book.setName("BOOK_APPOINTMENT");
            book.setEnabled(true);
            intents.put("BOOK_APPOINTMENT", book);

            AiIntent cancel = new AiIntent();
            cancel.setId(2);
            cancel.setName("CANCEL_APPOINTMENT");
            cancel.setEnabled(true);
            intents.put("CANCEL_APPOINTMENT", cancel);

            AiIntentFlow bookFlow = AiIntentFlow.builder()
                    .intent(book).version(1).active(true).flowDefinition(BOOK_APPOINTMENT_JSON).build();
            bookFlow.setId(101);
            flows.put(101, bookFlow);

            AiIntentFlow cancelFlow = AiIntentFlow.builder()
                    .intent(cancel).version(1).active(true).flowDefinition(CANCEL_FLOW_JSON).build();
            cancelFlow.setId(102);
            flows.put(102, cancelFlow);

            return conv;
        }
    }

    @Test
    void executesCompleteEndToEndBookAppointmentFlowAcrossTurnsWithConfirmationGuard() {
        EngineHarness h = new EngineHarness();
        AiConversation conv = h.seedDefaults();

        // Turn 1: Start intent with appointmentReason + date -> skips collect_reason, suggests Neurology
        FlowExecutionResult r1 = h.run(
                "I have a headache and need consultation today.",
                null,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.START_INTENT, "BOOK_APPOINTMENT",
                                null, null, null, Map.of("appointmentReason", "headache", "date", "today")),
                        true, null));

        assertThat(r1.status()).isEqualTo(FlowExecutionStatus.ACTIVE);
        assertThat(r1.currentStepId()).isEqualTo("select_specialty");
        assertThat(r1.waitingForInput()).isTrue();
        assertThat(r1.reply()).contains("Neurology");
        assertThat(h.toolCallLog).hasSize(1); // list_specialties only

        // Turn 2: Patient asks side question -> does NOT advance select_specialty
        ResumedConversationState resumed1 = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult rQuestion = h.run(
                "What are visiting hours?",
                resumed1,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.ASK_QUESTION, "BOOK_APPOINTMENT",
                                null, null, null, Map.of()),
                        true, null));
        assertThat(rQuestion.currentStepId()).isEqualTo("select_specialty");
        assertThat(rQuestion.reply()).contains("9 AM to 7 PM");

        // Turn 3: Accept specialty suggestion -> date already collected/normalized -> runs find_doctors -> pauses on select_doctor
        ResumedConversationState resumed2 = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult r3 = h.run(
                "Yes",
                resumed2,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.ACCEPT_SUGGESTION, "BOOK_APPOINTMENT",
                                null, null, "3", Map.of()),
                        true, null));

        assertThat(r3.currentStepId()).isEqualTo("select_doctor");
        assertThat(r3.waitingForInput()).isTrue();
        assertThat(r3.reply()).contains("Dr. Rao").contains("Dr. Nair");
        assertThat(h.stateService.findState(1, "patient-1").orElseThrow().collectedSlots().get("date"))
                .isEqualTo(LocalDate.now().toString());

        // Turn 4: Select doctor 15 -> filters slots -> pauses on select_time
        ResumedConversationState resumed3 = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult r4 = h.run(
                "Dr. Rao",
                resumed3,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT",
                                null, null, "15", Map.of()),
                        true, null));

        assertThat(r4.currentStepId()).isEqualTo("select_time");
        assertThat(r4.reply()).contains("10:00").contains("10:30").doesNotContain("11:00");

        // Turn 5: Select time 10:00 -> pauses on CONFIRM step (write tool NOT executed yet!)
        ResumedConversationState resumed4 = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult r5 = h.run(
                "10:00",
                resumed4,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT",
                                null, null, "10:00", Map.of()),
                        true, null));

        assertThat(r5.currentStepId()).isEqualTo("confirm_appointment");
        assertThat(r5.waitingForConfirmation()).isTrue();
        assertThat(r5.reply()).contains("headache").contains("10:00");
        assertThat(h.toolCallLog).noneMatch(c -> c.startsWith("book_appointment"));

        // Turn 6: Explicit confirmation -> runs book_appointment with confirmed=true -> RESPOND -> COMPLETED
        ResumedConversationState resumed5 = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult r6 = h.run(
                "Yes, book it",
                resumed5,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.CONFIRM_ACTION, "BOOK_APPOINTMENT",
                                null, null, null, Map.of()),
                        true, null));

        assertThat(r6.completed()).isTrue();
        assertThat(r6.status()).isEqualTo(FlowExecutionStatus.COMPLETED);
        assertThat(r6.currentStepId()).isNull();
        assertThat(r6.reply()).contains(LocalDate.now().toString()).contains("10:00");
        assertThat(h.toolCallLog).anyMatch(c -> c.startsWith("book_appointment:confirmed=true"));
    }

    @Test
    void invalidInterpreterOutputAndUnknownDoNotAdvanceFlow() {
        EngineHarness h = new EngineHarness();
        AiConversation conv = h.seedDefaults();
        h.stateService.startIntent(1, "patient-1", "BOOK_APPOINTMENT", Map.of());
        ResumedConversationState resumed = h.stateService.resume(1, "patient-1").orElseThrow();

        FlowExecutionResult invalidRes = h.run(
                "bad", resumed,
                new InterpretationOutcome(InterpretationResult.unknown(), false, "Invalid slot"));
        assertThat(invalidRes.currentStepId()).isEqualTo("collect_appointment_reason");
        assertThat(invalidRes.status()).isEqualTo(FlowExecutionStatus.ACTIVE);

        FlowExecutionResult unknownRes = h.run(
                "hmm", resumed,
                new InterpretationOutcome(InterpretationResult.unknown(), true, null));
        assertThat(unknownRes.currentStepId()).isEqualTo("collect_appointment_reason");
        assertThat(unknownRes.status()).isEqualTo(FlowExecutionStatus.ACTIVE);
    }

    @Test
    void cancelFlowAndSwitchIntentTransitionCleanly() {
        EngineHarness h = new EngineHarness();
        AiConversation conv = h.seedDefaults();
        h.stateService.startIntent(1, "patient-1", "BOOK_APPOINTMENT", Map.of("appointmentReason", "fever"));

        // Switch intent clears old slots and prompts for appointmentId
        ResumedConversationState resumed = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult switched = h.run(
                "Cancel my appointment instead", resumed,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.SWITCH_INTENT, "CANCEL_APPOINTMENT",
                                null, null, null, Map.of()),
                        true, null));
        assertThat(switched.intent()).isEqualTo("CANCEL_APPOINTMENT");
        assertThat(switched.currentStepId()).isEqualTo("collect_appt");
        ConversationStateView view = h.stateService.findState(1, "patient-1").orElseThrow();
        assertThat(view.collectedSlots()).doesNotContainKey("appointmentReason");

        // Cancel flow marks CANCELLED
        ResumedConversationState resumedCancel = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult cancelled = h.run(
                "never mind", resumedCancel,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.CANCEL_FLOW, "CANCEL_APPOINTMENT",
                                null, null, null, Map.of()),
                        true, null));
        assertThat(cancelled.status()).isEqualTo(FlowExecutionStatus.CANCELLED);
    }

    @Test
    void enforcesMaxTransitionsMissingStepAndToolFailure() {
        EngineHarness lowLimit = new EngineHarness(1);
        AiConversation conv = lowLimit.seedDefaults();
        FlowExecutionResult maxRes = lowLimit.run(
                "headache today", null,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.START_INTENT, "BOOK_APPOINTMENT",
                                null, null, null, Map.of("appointmentReason", "headache", "date", "today")),
                        true, null));
        // Exceeding max transitions marks FAILED cleanly without completing
        assertThat(maxRes.status()).isEqualTo(FlowExecutionStatus.FAILED);
        assertThat(maxRes.completed()).isFalse();

        // Missing step pointer fails safely
        EngineHarness h = new EngineHarness();
        AiConversation conv2 = h.seedDefaults();
        ConversationStateView started = h.stateService.startIntent(1, "patient-1", "BOOK_APPOINTMENT", Map.of());
        h.stateService.updateStepState(1, "patient-1", "non_existent_step", null, null, null, false, null);
        ResumedConversationState broken = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult missingStepRes = h.run(
                "hi", broken,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT",
                                "appointmentReason", "headache", null, Map.of()),
                        true, null));
        assertThat(missingStepRes.status()).isEqualTo(FlowExecutionStatus.FAILED);
        assertThat(started.flowVersion()).isEqualTo(1);
    }

    @Test
    void bookingToolFailureMarksFlowFailedAndDoesNotComplete() {
        EngineHarness h = new EngineHarness();
        h.failBookingTool = true;
        AiConversation conv = h.seedDefaults();

        h.stateService.startIntent(1, "patient-1", "BOOK_APPOINTMENT", Map.of(
                "appointmentReason", "headache", "date", "2026-12-06", "doctorId", 15, "startTime", "10:00"));
        h.stateService.updateStepState(1, "patient-1", "confirm_appointment", null, null, null, true, Map.of());

        ResumedConversationState resumed = h.stateService.resume(1, "patient-1").orElseThrow();
        FlowExecutionResult res = h.run(
                "yes", resumed,
                new InterpretationOutcome(
                        new InterpretationResult(InterpretationAction.CONFIRM_ACTION, "BOOK_APPOINTMENT",
                                null, null, null, Map.of()),
                        true, null));

        assertThat(res.status()).isEqualTo(FlowExecutionStatus.FAILED);
        assertThat(res.completed()).isFalse();
        assertThat(h.stateService.findState(1, "patient-1").orElseThrow().status())
                .isEqualTo(FlowExecutionStatus.FAILED);
    }
}
