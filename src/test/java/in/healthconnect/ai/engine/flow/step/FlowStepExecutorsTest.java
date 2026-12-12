package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.StepExecutionResult.Status;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.DataReference;
import in.healthconnect.ai.intent.flow.DisplayConfig;
import in.healthconnect.ai.intent.flow.FilterConfig;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.OptionSource;
import in.healthconnect.ai.intent.flow.OptionsConfig;
import in.healthconnect.ai.intent.flow.RecommendationConfig;
import in.healthconnect.ai.intent.flow.SelectMode;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.ValueSource;
import in.healthconnect.ai.intent.flow.ValueType;
import in.healthconnect.ai.support.DateResolver;
import in.healthconnect.ai.support.TimeResolver;
import in.healthconnect.ai.tool.dto.ToolResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FlowStepExecutorsTest {

    private FlowExecutionContext emptyCtx(String stepId) {
        return new FlowExecutionContext(
                1, "user-1", "BOOK_APPOINTMENT",
                new FlowDefinition("BOOK_APPOINTMENT", "Book", 1, List.of()),
                stepId, new HashMap<>(), new HashMap<>(), List.of(),
                null, null, false, Map.of(), null, ""
        );
    }

    private FlowStep collectStep(String id, String slot, ValueType type, Boolean required, String prompt) {
        return new FlowStep(
                id, StepType.COLLECT, slot, type, required, prompt,
                null, null, null, null, null, null, null,
                null, null, null, null, null
        );
    }

    @Test
    void collectHandlesValidInvalidMissingOptionalAndDateConversion() {
        CollectStepExecutor collect = new CollectStepExecutor(new DateResolver(), new TimeResolver());

        // Missing required slot -> WAIT_INPUT
        FlowStep reqAge = collectStep("s1", "age", ValueType.INTEGER, true, "Enter age");
        FlowExecutionContext ctx = emptyCtx("s1");
        StepExecutionResult waitRes = collect.execute(ctx, reqAge);
        assertThat(waitRes.status()).isEqualTo(Status.WAIT_INPUT);

        // Invalid integer -> WAIT_INPUT
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "age", "abc", null, Map.of()));
        StepExecutionResult badInt = collect.execute(ctx, reqAge);
        assertThat(badInt.status()).isEqualTo(Status.WAIT_INPUT);

        // Valid integer -> CONTINUE + typed Integer
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "age", "29", null, Map.of()));
        StepExecutionResult goodInt = collect.execute(ctx, reqAge);
        assertThat(goodInt.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("age")).isEqualTo(29);

        // Decimal & Boolean
        FlowStep decStep = collectStep("s_dec", "fee", ValueType.DECIMAL, true, "Fee?");
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "fee", "450.50", null, Map.of()));
        assertThat(collect.execute(ctx, decStep).status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("fee")).isEqualTo(new BigDecimal("450.50"));

        FlowStep boolStep = collectStep("s_bool", "insured", ValueType.BOOLEAN, true, "Insured?");
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "insured", "yes", null, Map.of()));
        assertThat(collect.execute(ctx, boolStep).status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("insured")).isEqualTo(Boolean.TRUE);

        // DATE normalization
        FlowStep dateStep = collectStep("s_date", "date", ValueType.DATE, true, "Date?");
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "date", "today", null, Map.of()));
        assertThat(collect.execute(ctx, dateStep).status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("date")).isEqualTo(LocalDate.now().toString());

        // TIME normalization (12h -> canonical 24h)
        FlowStep timeStep = collectStep("s_time", "startTime", ValueType.TIME, true, "Time?");
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "startTime", "2pm", null, Map.of()));
        assertThat(collect.execute(ctx, timeStep).status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("startTime")).isEqualTo("14:00");

        // Optional slot without prompt -> skipped cleanly
        FlowStep optionalStep = collectStep("s_opt", "notes", ValueType.STRING, false, null);
        assertThat(collect.execute(ctx, optionalStep).status()).isEqualTo(Status.CONTINUE);
    }

    @Test
    void selectHandlesChooseAndSuggestAcceptRejectAndFiltering() {
        ToolExecutionPort toolPort = (name, inputs, confirmed) -> new ToolResult(
                true,
                List.of(
                        Map.of("id", 3, "name", "Neurology"),
                        Map.of("id", 5, "name", "Cardiology")
                ),
                "ok"
        );
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage) {
                return new LlmResponse("Neurology", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(toolPort, stubLlm);

        FlowStep suggestStep = new FlowStep(
                "select_spec", StepType.SELECT, null, null, true, null,
                SelectMode.SUGGEST,
                new OptionsConfig(OptionSource.TOOL, "list_specialties", null, null),
                new RecommendationConfig(List.of("appointmentReason")),
                new DisplayConfig("name", "id"),
                "specialtyId", null, null,
                null, null, null, null, null
        );
        FlowExecutionContext ctx = emptyCtx("select_spec");
        ctx.getCollectedSlots().put("appointmentReason", "headache");

        // Presents suggestion
        StepExecutionResult suggested = select.execute(ctx, suggestStep);
        assertThat(suggested.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(ctx.getPendingSuggestion()).isEqualTo(new OptionItem("3", "Neurology"));

        // Reject suggestion -> clears pending suggestion & keeps options
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.REJECT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "3", Map.of()));
        StepExecutionResult rejected = select.execute(ctx, suggestStep);
        assertThat(rejected.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(ctx.getPendingSuggestion()).isNull();
        assertThat(ctx.getAvailableOptions()).hasSize(2);

        // Choose valid option -> saves Integer ID
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "5", Map.of()));
        StepExecutionResult chosen = select.execute(ctx, suggestStep);
        assertThat(chosen.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("specialtyId")).isEqualTo(5);

        // Suggest acceptance path
        FlowExecutionContext acceptCtx = emptyCtx("select_spec");
        acceptCtx.getCollectedSlots().put("appointmentReason", "headache");
        select.execute(acceptCtx, suggestStep);
        acceptCtx.setInterpretation(new InterpretationResult(
                InterpretationAction.ACCEPT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "3", Map.of()));
        assertThat(select.execute(acceptCtx, suggestStep).status()).isEqualTo(Status.CONTINUE);
        assertThat(acceptCtx.getCollectedSlots().get("specialtyId")).isEqualTo(3);

        // Invalid option ID -> stays on WAIT_INPUT
        FlowExecutionContext badChoiceCtx = emptyCtx("select_spec");
        badChoiceCtx.setAvailableOptions(List.of(new OptionItem("5", "Cardiology")));
        badChoiceCtx.setInterpretation(new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "999", Map.of()));
        assertThat(select.execute(badChoiceCtx, suggestStep).status()).isEqualTo(Status.WAIT_INPUT);

        // Filter + childrenPath test (doctor slots)
        FilterConfig filter = new FilterConfig();
        filter.setField("doctorId");
        filter.setEquals(new DataReference(ValueSource.SLOT, "doctorId", null, null));
        FlowStep findDoctorsStep = new FlowStep(
                "find_doctors", StepType.TOOL, null, null, null, null,
                null, null, null, null, "doctors", null, null,
                "find_available_doctors", Map.of(), false, null, null
        );
        FlowStep timeStep = new FlowStep(
                "select_time", StepType.SELECT, null, null, true, null,
                SelectMode.CHOOSE,
                new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_doctors", "doctors"),
                null, null, "startTime", filter, "slots",
                null, null, null, null, null
        );
        FlowExecutionContext timeCtx = new FlowExecutionContext(
                1, "user-1", "BOOK_APPOINTMENT",
                new FlowDefinition("BOOK_APPOINTMENT", "Book", 1, List.of(findDoctorsStep, timeStep)),
                "select_time", new HashMap<>(), new HashMap<>(), List.of(),
                null, null, false, Map.of(), null, ""
        );
        timeCtx.getCollectedSlots().put("doctorId", 15);
        timeCtx.getStepOutputs().put("find_doctors", List.of(
                Map.of("doctorId", 15, "name", "Dr. Rao", "slots", List.of("10:00", "10:30")),
                Map.of("doctorId", 16, "name", "Dr. Nair", "slots", List.of("11:00"))
        ));
        StepExecutionResult timePrompt = select.execute(timeCtx, timeStep);
        assertThat(timePrompt.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(timeCtx.getAvailableOptions()).extracting(OptionItem::id).containsExactly("10:00", "10:30");
    }

    @Test
    void toolStepResolvesInputsEnforcesConfirmationAndHandlesFailure() {
        List<String> executedTools = new ArrayList<>();
        ToolExecutionPort port = (toolName, inputs, confirmed) -> {
            executedTools.add(toolName + ":" + confirmed);
            if ("fail_tool".equals(toolName)) {
                return new ToolResult(false, null, "downstream error");
            }
            return new ToolResult(true, Map.of("bookingId", 88), "ok");
        };
        ToolStepExecutor executor = new ToolStepExecutor(port);

        FlowStep writeStep = new FlowStep(
                "book_step", StepType.TOOL, null, null, null, null,
                null, null, null, null, "booking", null, null,
                "book_appointment",
                Map.of(
                        "doctorId", new DataReference(ValueSource.SLOT, "doctorId", null, null),
                        "source", new DataReference(ValueSource.CONSTANT, null, null, "AI")
                ),
                true, null, null
        );

        // Missing input -> FAILED
        FlowExecutionContext missingInputCtx = emptyCtx("book_step");
        missingInputCtx.setConfirmationGrantedForTurn(true);
        assertThat(executor.execute(missingInputCtx, writeStep).status()).isEqualTo(Status.FAILED);
        assertThat(executedTools).isEmpty();

        // Missing confirmation -> FAILED (write tool NOT executed)
        FlowExecutionContext unconfirmedCtx = emptyCtx("book_step");
        unconfirmedCtx.getCollectedSlots().put("doctorId", 15);
        assertThat(executor.execute(unconfirmedCtx, writeStep).status()).isEqualTo(Status.FAILED);
        assertThat(executedTools).isEmpty();

        // Confirmed -> executes with confirmed=true and stores output
        FlowExecutionContext confirmedCtx = emptyCtx("book_step");
        confirmedCtx.getCollectedSlots().put("doctorId", 15);
        confirmedCtx.setConfirmationGrantedForTurn(true);
        StepExecutionResult okRes = executor.execute(confirmedCtx, writeStep);
        assertThat(okRes.status()).isEqualTo(Status.CONTINUE);
        assertThat(executedTools).containsExactly("book_appointment:true");
        assertThat(confirmedCtx.getStepOutputs().get("book_step")).isEqualTo(Map.of("bookingId", 88));
        assertThat(confirmedCtx.isConfirmationGrantedForTurn()).isFalse();

        // Tool failure -> FAILED
        FlowStep failStep = new FlowStep(
                "fail_step", StepType.TOOL, null, null, null, null,
                null, null, null, null, "out", null, null,
                "fail_tool", Map.of(), false, null, null
        );
        assertThat(executor.execute(emptyCtx("fail_step"), failStep).status()).isEqualTo(Status.FAILED);
    }

    @Test
    void confirmAndRespondHandlePendingAcceptDeclineAndCompletion() {
        ConfirmStepExecutor confirm = new ConfirmStepExecutor();
        RespondStepExecutor respond = new RespondStepExecutor();

        FlowStep confirmStep = new FlowStep(
                "confirm", StepType.CONFIRM, null, null, null, null,
                null, null, null, null, null, null, null,
                null, null, null,
                "Confirm booking for {{appointmentReason}}?",
                List.of("appointmentReason", "date")
        );
        FlowExecutionContext ctx = emptyCtx("confirm");
        ctx.getCollectedSlots().put("appointmentReason", "headache");
        ctx.getCollectedSlots().put("date", "2026-12-06");

        // Enter confirm -> WAIT_CONFIRMATION
        StepExecutionResult waitConfirm = confirm.execute(ctx, confirmStep);
        assertThat(waitConfirm.status()).isEqualTo(Status.WAIT_CONFIRMATION);
        assertThat(ctx.isConfirmationPending()).isTrue();
        assertThat(waitConfirm.message()).contains("headache").contains("2026-12-06");

        // Decline -> WAIT_INPUT, confirmationGrantedForTurn stays false
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.DECLINE_ACTION, "BOOK_APPOINTMENT", null, null, null, Map.of()));
        StepExecutionResult declined = confirm.execute(ctx, confirmStep);
        assertThat(declined.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(ctx.isConfirmationPending()).isFalse();
        assertThat(ctx.isConfirmationGrantedForTurn()).isFalse();

        // Re-prompt confirm then Accept -> CONTINUE + confirmationGrantedForTurn = true
        confirm.execute(ctx, confirmStep);
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.CONFIRM_ACTION, "BOOK_APPOINTMENT", null, null, null, Map.of()));
        StepExecutionResult accepted = confirm.execute(ctx, confirmStep);
        assertThat(accepted.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.isConfirmationPending()).isFalse();
        assertThat(ctx.isConfirmationGrantedForTurn()).isTrue();

        // Respond renders placeholders and completes
        FlowStep respondStep = new FlowStep(
                "done", StepType.RESPOND, null, null, null, null,
                null, null, null, null, null, null, null,
                null, null, null,
                "Booked for {{date}} ({{appointmentReason}}).", null
        );
        StepExecutionResult completed = respond.execute(ctx, respondStep);
        assertThat(completed.status()).isEqualTo(Status.COMPLETED);
        assertThat(completed.message()).isEqualTo("Booked for 2026-12-06 (headache).");
    }
}
