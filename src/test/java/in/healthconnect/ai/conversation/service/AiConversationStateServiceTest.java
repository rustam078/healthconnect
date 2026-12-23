package in.healthconnect.ai.conversation.service;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationState;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.repository.AiConversationRepository;
import in.healthconnect.ai.conversation.repository.AiConversationStateRepository;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.conversation.service.AiConversationStateService.StepStateUpdate;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.intent.entity.AgentMode;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Proxy;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiConversationStateServiceTest {

    private static final String BOOK_V1_JSON = """
            {
              "intent": "BOOK_APPOINTMENT",
              "name": "Book Appointment",
              "version": 1,
              "steps": [
                {"id": "collect_reason", "type": "COLLECT", "slot": "appointmentReason", "valueType": "STRING"},
                {"id": "select_specialty", "type": "SELECT", "saveAs": "specialtyId"},
                {"id": "confirm_booking", "type": "CONFIRM", "message": "Confirm booking?"}
              ]
            }
            """;

    private static final String BOOK_V2_JSON = """
            {
              "intent": "BOOK_APPOINTMENT",
              "name": "Book Appointment v2",
              "version": 2,
              "steps": [
                {"id": "v2_step_1", "type": "COLLECT", "slot": "appointmentReason", "valueType": "STRING"}
              ]
            }
            """;

    private static final String CANCEL_V1_JSON = """
            {
              "intent": "CANCEL_APPOINTMENT",
              "name": "Cancel Appointment",
              "version": 1,
              "steps": [
                {"id": "collect_appt_id", "type": "COLLECT", "slot": "appointmentId", "valueType": "INTEGER"}
              ]
            }
            """;

    private static class InMemoryHarness {
        final Map<Integer, AiConversation> conversations = new HashMap<>();
        final Map<Integer, AiConversationState> statesByConvId = new HashMap<>();
        final Map<String, AiIntent> intentsByName = new HashMap<>();
        final Map<Integer, AiIntentFlow> flowsById = new HashMap<>();
        final AtomicInteger stateSeq = new AtomicInteger(100);
        final JsonMapper mapper = JsonMapper.builder().build();
        final AiConversationStateService service;

        InMemoryHarness() {
            AiConversationRepository convRepo = (AiConversationRepository) Proxy.newProxyInstance(
                    AiConversationRepository.class.getClassLoader(),
                    new Class<?>[]{AiConversationRepository.class},
                    (proxy, method, args) -> {
                        if ("findById".equals(method.getName())) {
                            return Optional.ofNullable(conversations.get((Integer) args[0]));
                        }
                        throw new UnsupportedOperationException(method.getName());
                    }
            );

            AiConversationStateRepository stateRepo = (AiConversationStateRepository) Proxy.newProxyInstance(
                    AiConversationStateRepository.class.getClassLoader(),
                    new Class<?>[]{AiConversationStateRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findByConversationId" -> Optional.ofNullable(statesByConvId.get((Integer) args[0]));
                        case "save" -> {
                            AiConversationState st = (AiConversationState) args[0];
                            if (st.getId() == null) {
                                st.setId(stateSeq.getAndIncrement());
                            }
                            statesByConvId.put(st.getConversationId(), st);
                            yield st;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            AiIntentRepository intentRepo = (AiIntentRepository) Proxy.newProxyInstance(
                    AiIntentRepository.class.getClassLoader(),
                    new Class<?>[]{AiIntentRepository.class},
                    (proxy, method, args) -> {
                        if ("findByName".equals(method.getName())) {
                            return Optional.ofNullable(intentsByName.get((String) args[0]));
                        }
                        throw new UnsupportedOperationException(method.getName());
                    }
            );

            AiIntentFlowRepository flowRepo = (AiIntentFlowRepository) Proxy.newProxyInstance(
                    AiIntentFlowRepository.class.getClassLoader(),
                    new Class<?>[]{AiIntentFlowRepository.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(flowsById.get((Integer) args[0]));
                        case "findFirstByIntent_IdAndActiveTrueOrderByIdDesc" -> {
                            Integer intentId = (Integer) args[0];
                            yield flowsById.values().stream()
                                    .filter(f -> Boolean.TRUE.equals(f.getActive()))
                                    .filter(f -> f.getIntent() != null && intentId.equals(f.getIntent().getId()))
                                    .max(Comparator.comparing(AiIntentFlow::getId));
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    }
            );

            service = new AiConversationStateService(
                    convRepo,
                    stateRepo,
                    intentRepo,
                    flowRepo,
                    new FlowDefinitionValidator(mapper),
                    new ConversationStateJsonCodec(mapper),
                    new ConversationStateMapper(new ConversationStateJsonCodec(mapper))
            );
        }

        void addConversation(int id, String sessionId, String userRef) {
            AiConversation conv = AiConversation.builder()
                    .sessionId(sessionId)
                    .userRef(userRef)
                    .status("ACTIVE")
                    .build();
            conv.setId(id);
            conversations.put(id, conv);
        }

        AiIntent addIntent(int id, String name, boolean enabled) {
            AiIntent intent = new AiIntent();
            intent.setId(id);
            intent.setName(name);
            intent.setDescription(name);
            intent.setEnabled(enabled);
            intentsByName.put(name, intent);
            return intent;
        }

        AiIntentFlow addFlow(int id, AiIntent intent, boolean active, String json) {
            AiIntentFlow flow = AiIntentFlow.builder()
                    .intent(intent)
                    .active(active)
                    .flowDefinition(json)
                    .build();
            flow.setId(id);
            flowsById.put(id, flow);
            return flow;
        }
    }

    @Test
    void createsRetrievesAndResumesStateWithTypedJsonSlots() {
        InMemoryHarness h = new InMemoryHarness();
        h.addConversation(1, "sess-1", "user-42");
        AiIntent book = h.addIntent(10, "BOOK_APPOINTMENT", true);
        h.addFlow(101, book, true, BOOK_V1_JSON);

        assertThat(h.service.findState(1, "user-42")).isEmpty();

        ConversationStateView started = h.service.startIntent(
                1, "user-42", "BOOK_APPOINTMENT",
                Map.of("appointmentReason", "headache", "date", "2026-12-06")
        );

        assertThat(started.activeIntent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(started.flowId()).isEqualTo(101);
        assertThat(started.currentStepId()).isEqualTo("collect_reason");
        assertThat(started.status()).isEqualTo(FlowExecutionStatus.ACTIVE);

        h.service.updateCollectedSlots(1, "user-42", Map.of("doctorId", 15, "specialtyId", 3));
        h.service.updateStepState(1, "user-42", new StepStateUpdate(
                "confirm_booking",
                null,
                List.of(new OptionItem("15", "Dr. Rao")),
                new OptionItem("15", "Dr. Rao"),
                new OptionItem("3", "Neurology"),
                true,
                Map.of("appointmentId", 99, "doctorId", 15)));

        ResumedConversationState resumed = h.service.resume(1, "user-42").orElseThrow();
        ConversationStateView view = resumed.state();

        assertThat(view.currentStepId()).isEqualTo("confirm_booking");
        assertThat(view.collectedSlots().get("doctorId")).isInstanceOf(Integer.class).isEqualTo(15);
        assertThat(view.collectedSlots().get("specialtyId")).isInstanceOf(Integer.class).isEqualTo(3);
        assertThat(view.collectedSlots().get("date")).isEqualTo("2026-12-06");
        assertThat(view.availableOptions()).containsExactly(new OptionItem("15", "Dr. Rao"));
        assertThat(view.selectedOption()).isEqualTo(new OptionItem("15", "Dr. Rao"));
        assertThat(view.pendingSuggestion()).isEqualTo(new OptionItem("3", "Neurology"));
        assertThat(view.confirmationPending()).isTrue();
        assertThat(view.pendingConfirmation().get("appointmentId")).isInstanceOf(Integer.class).isEqualTo(99);
        assertThat(resumed.pinnedFlow().steps()).extracting(s -> s.id()).contains("collect_reason");
    }

    @Test
    void preservesPinnedFlowWhenNewerFlowIsPublishedAndFailsIfPinnedUnavailable() {
        InMemoryHarness h = new InMemoryHarness();
        h.addConversation(1, "sess-1", "user-42");
        AiIntent book = h.addIntent(10, "BOOK_APPOINTMENT", true);
        AiIntentFlow v1 = h.addFlow(101, book, true, BOOK_V1_JSON);

        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of());

        // Admin deactivates the pinned flow and publishes a newer one
        v1.setActive(false);
        h.addFlow(102, book, true, BOOK_V2_JSON);

        // Conversation keeps its pinned flow (by id = 101), not the newer active one.
        ResumedConversationState resumed = h.service.resume(1, "user-42").orElseThrow();
        assertThat(resumed.state().flowId()).isEqualTo(101);
        assertThat(resumed.pinnedFlow().steps()).extracting(s -> s.id()).contains("select_specialty");

        // Remove historical v1 entirely -> must fail with controlled 409, never fall back to v2
        h.flowsById.remove(101);
        assertThatThrownBy(() -> h.service.resume(1, "user-42"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void switchIntentClearsPreviousIntentSlotsAndRefusesSilentOverwriteOnStart() {
        InMemoryHarness h = new InMemoryHarness();
        h.addConversation(1, "sess-1", "user-42");
        AiIntent book = h.addIntent(10, "BOOK_APPOINTMENT", true);
        AiIntent cancel = h.addIntent(11, "CANCEL_APPOINTMENT", true);
        h.addFlow(101, book, true, BOOK_V1_JSON);
        h.addFlow(102, cancel, true, CANCEL_V1_JSON);

        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of("appointmentReason", "fever"));

        // Starting another intent without explicit switch must fail
        assertThatThrownBy(() -> h.service.startIntent(1, "user-42", "CANCEL_APPOINTMENT", Map.of()))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        // Explicit switch clears old slots/options and initializes target intent
        ConversationStateView switched = h.service.switchIntent(
                1, "user-42", "CANCEL_APPOINTMENT", Map.of("appointmentId", 77));
        assertThat(switched.activeIntent()).isEqualTo("CANCEL_APPOINTMENT");
        assertThat(switched.currentStepId()).isEqualTo("collect_appt_id");
        assertThat(switched.collectedSlots()).containsExactlyEntriesOf(Map.of("appointmentId", 77));
        assertThat(switched.collectedSlots()).doesNotContainKey("appointmentReason");
    }

    @Test
    void recordsHintsThatSurviveResumeAndClearOnSwitch() {
        InMemoryHarness h = new InMemoryHarness();
        h.addConversation(1, "sess-1", "user-42");
        AiIntent book = h.addIntent(10, "BOOK_APPOINTMENT", true);
        AiIntent cancel = h.addIntent(11, "CANCEL_APPOINTMENT", true);
        h.addFlow(101, book, true, BOOK_V1_JSON);
        h.addFlow(102, cancel, true, CANCEL_V1_JSON);

        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of("appointmentReason", "pain"));
        h.service.recordHints(1, "user-42", Map.of("specialtyId", "cardiology", "startTime", "11am"));

        // Hints persist across a resume (so a later SELECT step can still use them)
        ConversationStateView resumed = h.service.resume(1, "user-42").orElseThrow().state();
        assertThat(resumed.hints()).containsExactlyInAnyOrderEntriesOf(
                Map.of("specialtyId", "cardiology", "startTime", "11am"));

        // Switching intents clears the prior intent's hints
        ConversationStateView switched = h.service.switchIntent(1, "user-42", "CANCEL_APPOINTMENT", Map.of());
        assertThat(switched.hints()).isEmpty();
    }

    @Test
    void handlesGeneralNoFlowCancelCompleteAndOwnershipEnforcement() {
        InMemoryHarness h = new InMemoryHarness();
        h.addConversation(1, "sess-1", "user-42");
        h.addIntent(10, "BOOK_APPOINTMENT", true);
        h.addIntent(12, "GENERAL", true);
        h.addFlow(101, h.intentsByName.get("BOOK_APPOINTMENT"), true, BOOK_V1_JSON);

        ConversationStateView general = h.service.startIntent(1, "user-42", "GENERAL", Map.of());
        assertThat(general.status()).isEqualTo(FlowExecutionStatus.IDLE);
        assertThat(general.activeIntent()).isNull();
        assertThat(general.flowId()).isNull();

        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of("appointmentReason", "cough"));
        ConversationStateView cancelled = h.service.cancelFlow(1, "user-42");
        assertThat(cancelled.status()).isEqualTo(FlowExecutionStatus.CANCELLED);
        assertThat(cancelled.confirmationPending()).isFalse();
        assertThat(cancelled.currentStepId()).isNull();

        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of("appointmentReason", "fever"));
        ConversationStateView completed = h.service.completeFlow(1, "user-42");
        assertThat(completed.status()).isEqualTo(FlowExecutionStatus.COMPLETED);
        assertThat(completed.currentStepId()).isNull();

        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of("appointmentReason", "migraine"));
        ConversationStateView failed = h.service.failFlow(1, "user-42");
        assertThat(failed.status()).isEqualTo(FlowExecutionStatus.FAILED);
        assertThat(failed.currentStepId()).isNull();

        // Ownership check
        assertThatThrownBy(() -> h.service.findState(1, "other-user"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void pausesBookingForAgentThenResumesItOnExit() {
        InMemoryHarness h = new InMemoryHarness();
        h.addConversation(1, "sess-1", "user-42");
        AiIntent book = h.addIntent(10, "BOOK_APPOINTMENT", true);
        h.addFlow(101, book, true, BOOK_V1_JSON);
        AiIntent myAppts = h.addIntent(11, "MY_APPOINTMENTS", true);
        myAppts.setMode(AgentMode.AGENT);

        // Booking beech me - ek slot collected, select step pe.
        h.service.startIntent(1, "user-42", "BOOK_APPOINTMENT", Map.of("appointmentReason", "fever"));
        h.service.updateStepState(1, "user-42", new StepStateUpdate("select_specialty", null,
                List.of(new OptionItem("5", "Cardiology", Map.of())), null, null, false, Map.of()));

        // Switch to MY_APPOINTMENTS (AGENT) -> booking pause ho jaaye.
        ConversationStateView paused = h.service.pauseForAgent(1, "user-42", "MY_APPOINTMENTS");
        assertThat(paused.activeIntent()).isEqualTo("MY_APPOINTMENTS");
        assertThat(paused.status()).isEqualTo(FlowExecutionStatus.ACTIVE);
        assertThat(paused.currentStepId()).isNull();   // agent ke paas koi flow step nahi

        // Agent-active state resume karo -> AGENT intent ka koi pinned flow load nahi hona chahiye (crash guard).
        ResumedConversationState agentResume = h.service.resume(1, "user-42").orElseThrow();
        assertThat(agentResume.pinnedFlow()).isNull();

        // Reminder ke liye paused booking ka snapshot peek ho jaaye.
        assertThat(h.service.peekPausedFlow(1, "user-42")).isPresent()
                .get().satisfies(p -> assertThat(p.activeIntent()).isEqualTo("BOOK_APPOINTMENT"));

        // "bas" -> booking wapas restore.
        ConversationStateView resumed = h.service.resumePausedFlow(1, "user-42");
        assertThat(resumed).isNotNull();
        assertThat(resumed.activeIntent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(resumed.currentStepId()).isEqualTo("select_specialty");
        assertThat(resumed.collectedSlots()).containsEntry("appointmentReason", "fever");
        assertThat(resumed.availableOptions()).hasSize(1);
        assertThat(resumed.status()).isEqualTo(FlowExecutionStatus.ACTIVE);

        // Dobara resume -> ab koi paused flow nahi.
        assertThat(h.service.resumePausedFlow(1, "user-42")).isNull();
        assertThat(h.service.peekPausedFlow(1, "user-42")).isEmpty();
    }
}
