package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.value.ValueType;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import in.healthconnect.ai.conversation.entity.MessageRole;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InterpreterContextBuilderTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final FlowDefinitionValidator flowValidator = new FlowDefinitionValidator(jsonMapper);

    private AiIntentRepository stubIntentRepo(List<AiIntent> allIntentsInDb) {
        return (AiIntentRepository) Proxy.newProxyInstance(
                AiIntentRepository.class.getClassLoader(),
                new Class<?>[]{AiIntentRepository.class},
                (proxy, method, args) -> {
                    if ("findByEnabledTrueOrderByIdAsc".equals(method.getName())) {
                        return allIntentsInDb.stream().filter(AiIntent::isEnabled).toList();
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    private AiIntentFlowRepository stubFlowRepo(List<AiIntentFlow> activeFlows) {
        return (AiIntentFlowRepository) Proxy.newProxyInstance(
                AiIntentFlowRepository.class.getClassLoader(),
                new Class<?>[]{AiIntentFlowRepository.class},
                (proxy, method, args) -> {
                    if ("findByIntent_IdInAndActiveTrueOrderByIdDesc".equals(method.getName())) {
                        @SuppressWarnings("unchecked")
                        Collection<Integer> ids = (Collection<Integer>) args[0];
                        return activeFlows.stream()
                                .filter(f -> Boolean.TRUE.equals(f.getActive()))
                                .filter(f -> f.getIntent() != null && ids.contains(f.getIntent().getId()))
                                .toList();
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    @Test
    void allowsBookAppointmentWithFlowAndGeneralWithoutFlowWhileExcludingNoFlowDisabledAndInvalidFlows() {
        AiIntent bookIntent = intent(1, "BOOK_APPOINTMENT", "Book an appointment", true);
        AiIntent myAppointments = intent(2, "MY_APPOINTMENTS", "View appointments", true);
        AiIntent myReports = intent(3, "MY_REPORTS", "View reports", true);
        AiIntent brokenJsonIntent = intent(4, "BROKEN_FLOW_INTENT", "Broken flow", true);
        AiIntent invalidSchemaIntent = intent(5, "DUPLICATE_STEP_INTENT", "Duplicate step ids", true);
        AiIntent disabledIntent = intent(6, "DISABLED_INTENT", "Disabled", false);
        AiIntent general = intent(7, "GENERAL", "General hospital questions", true);

        String bookFlowJson = """
                {
                  "intent": "BOOK_APPOINTMENT",
                  "name": "Book Appointment",
                  "version": 1,
                  "steps": [
                    {"id": "collect_reason", "type": "COLLECT", "slot": "appointmentReason", "valueType": "STRING"},
                    {"id": "select_specialty", "type": "SELECT", "saveAs": "specialtyId"},
                    {"id": "collect_date", "type": "COLLECT", "slot": "date", "valueType": "DATE"},
                    {"id": "find_doctors", "type": "TOOL", "tool": "find_available_doctors", "saveAs": "doctors"},
                    {"id": "select_doctor", "type": "SELECT", "saveAs": "doctorId"},
                    {"id": "book", "type": "TOOL", "tool": "book_appointment", "saveAs": "booking"}
                  ]
                }
                """;
        String duplicateStepJson = """
                {
                  "intent": "DUPLICATE_STEP_INTENT",
                  "name": "Bad Flow",
                  "version": 1,
                  "steps": [
                    {"id": "same_id", "type": "COLLECT", "slot": "x"},
                    {"id": "same_id", "type": "COLLECT", "slot": "y"}
                  ]
                }
                """;

        AiIntentFlow bookFlow = AiIntentFlow.builder()
                .intent(bookIntent).active(true).flowDefinition(bookFlowJson).build();
        AiIntentFlow brokenFlow = AiIntentFlow.builder()
                .intent(brokenJsonIntent).active(true).flowDefinition("{not valid json").build();
        AiIntentFlow invalidFlow = AiIntentFlow.builder()
                .intent(invalidSchemaIntent).active(true).flowDefinition(duplicateStepJson).build();
        AiIntentFlow disabledFlow = AiIntentFlow.builder()
                .intent(disabledIntent).active(true).flowDefinition(bookFlowJson).build();

        InterpreterContextBuilder builder = new InterpreterContextBuilder(
                stubIntentRepo(List.of(
                        bookIntent, myAppointments, myReports, brokenJsonIntent, invalidSchemaIntent, disabledIntent, general)),
                stubFlowRepo(List.of(bookFlow, brokenFlow, invalidFlow, disabledFlow)),
                flowValidator
        );

        InterpreterContext ctx = builder.build(
                new InterpreterContextBuilder.ContextInput(null, null, null, List.of(), null, false, Map.of(), List.of()));

        assertThat(ctx.allowedIntents()).extracting(IntentInfo::name)
                .containsExactly("BOOK_APPOINTMENT", "GENERAL");
        assertThat(ctx.intentExtractableSlots().keySet())
                .containsExactly("BOOK_APPOINTMENT", "GENERAL");
        assertThat(ctx.intentExtractableSlots().get("BOOK_APPOINTMENT"))
                .containsExactly(
                        new SlotDefinition("appointmentReason", ValueType.STRING),
                        new SlotDefinition("date", ValueType.DATE)
                );
        assertThat(ctx.intentExtractableSlots().get("GENERAL")).isEmpty();
        assertThat(ctx.declaredSlots()).isEmpty();
    }

    @Test
    void buildFromStatePopulatesSavedStepOptionsSuggestionConfirmationAndTypedSlots() {
        AiIntent bookIntent = intent(1, "BOOK_APPOINTMENT", "Book an appointment", true);
        String bookFlowJson = """
                {
                  "intent": "BOOK_APPOINTMENT",
                  "name": "Book Appointment",
                  "version": 1,
                  "steps": [
                    {"id": "collect_reason", "type": "COLLECT", "slot": "appointmentReason", "valueType": "STRING"},
                    {"id": "select_specialty", "type": "SELECT", "saveAs": "specialtyId"}
                  ]
                }
                """;
        AiIntentFlow bookFlow = AiIntentFlow.builder()
                .intent(bookIntent).active(true).flowDefinition(bookFlowJson).build();

        FlowStep step1 = FlowStep.builder()
                .id("collect_reason").type(StepType.COLLECT).slot("appointmentReason")
                .valueType(ValueType.STRING).required(true).prompt("What is the reason?")
                .build();
        FlowStep step2 = FlowStep.builder()
                .id("select_specialty").type(StepType.SELECT).saveAs("specialtyId")
                .build();
        FlowDefinition pinnedFlow = new FlowDefinition("BOOK_APPOINTMENT", "Book Appointment", List.of(step1, step2));

        ConversationStateView stateView = ConversationStateView.builder()
                .id(10)
                .conversationId(1)
                .activeIntent("BOOK_APPOINTMENT")
                .flowId(101)
                .currentStepId("select_specialty")
                .collectedSlots(Map.of("appointmentReason", "headache", "doctorId", 12))
                .stepOutputs(Map.of())
                .availableOptions(List.of(new OptionItem("3", "Neurology")))
                .pendingSuggestion(new OptionItem("3", "Neurology"))
                .confirmationPending(false)
                .pendingConfirmation(Map.of())
                .status(FlowExecutionStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .hints(Map.of())
                .build();
        List<ChatTurn> recent = List.of(new ChatTurn(MessageRole.USER, "I have a headache"));

        InterpreterContextBuilder builder = new InterpreterContextBuilder(
                stubIntentRepo(List.of(bookIntent)),
                stubFlowRepo(List.of(bookFlow)),
                flowValidator
        );
        InterpreterContext ctx = builder.buildFromState(
                new ResumedConversationState(stateView, pinnedFlow), recent);

        assertThat(ctx.activeIntent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(ctx.currentStepId()).isEqualTo("select_specialty");
        assertThat(ctx.currentStepType()).isEqualTo(StepType.SELECT);
        // A SELECT step now exposes its saveAs as the expected slot (so change/reset can target it).
        assertThat(ctx.expectedSlot()).isEqualTo("specialtyId");
        assertThat(ctx.availableOptions()).containsExactly(new OptionItem("3", "Neurology"));
        assertThat(ctx.pendingSuggestion()).isEqualTo(new OptionItem("3", "Neurology"));
        assertThat(ctx.collectedSlots().get("doctorId")).isEqualTo(12);
        assertThat(ctx.recentHistory()).hasSize(1);
        assertThat(ctx.declaredSlots()).containsExactly("appointmentReason");
        assertThat(ctx.declaredSlots()).doesNotContain("specialtyId");
    }

    private AiIntent intent(int id, String name, String desc, boolean enabled) {
        AiIntent intent = new AiIntent();
        intent.setId(id);
        intent.setName(name);
        intent.setDescription(desc);
        intent.setEnabled(enabled);
        return intent;
    }
}
