package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.OptionMatcher;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.StepExecutionResult.Status;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.value.DataReference;
import in.healthconnect.ai.intent.flow.config.DisplayConfig;
import in.healthconnect.ai.intent.flow.config.ListSection;
import tools.jackson.databind.json.JsonMapper;
import in.healthconnect.ai.intent.flow.config.FilterConfig;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.config.OptionSource;
import in.healthconnect.ai.intent.flow.config.OptionsConfig;
import in.healthconnect.ai.intent.flow.config.RecommendationConfig;
import in.healthconnect.ai.intent.flow.config.SelectMode;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.value.ValueSource;
import in.healthconnect.ai.intent.flow.value.ValueType;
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
        return FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("BOOK_APPOINTMENT")
                .flowDefinition(new FlowDefinition("BOOK_APPOINTMENT", "Book", List.of()))
                .currentStepId(stepId)
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .rawUserMessage("")
                .build();
    }

    private FlowStep collectStep(String id, String slot, ValueType type, Boolean required, String prompt) {
        return FlowStep.builder()
                .id(id).type(StepType.COLLECT).slot(slot).valueType(type).required(required).prompt(prompt)
                .build();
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
    void collectPicksOneOfThePromptVariants() {
        CollectStepExecutor collect = new CollectStepExecutor(new DateResolver(), new TimeResolver());
        List<String> variants = List.of(
                "Which date?", "Pick a date", "What date works?", "Choose a date", "Your preferred date?");
        FlowStep dateStep = FlowStep.builder()
                .id("collect_date").type(StepType.COLLECT).slot("date").valueType(ValueType.DATE).required(true)
                .prompts(variants)
                .build();

        StepExecutionResult res = collect.execute(emptyCtx("collect_date"), dateStep);

        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(variants).contains(res.message());
    }

    @Test
    void selectRendersOptionLabelFromDisplayTemplate() {
        SelectStepExecutor select = new SelectStepExecutor(
                null, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep doctorStep = FlowStep.builder()
                .id("select_doctor").type(StepType.SELECT).required(true).prompt("Choose a doctor:")
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_doctors", null))
                .display(new DisplayConfig("name", "doctorId", "Dr {name} - {qualification} ₹{consultationFee}"))
                .saveAs("doctorId")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_doctor");
        ctx.getStepOutputs().put("find_doctors",
                List.of(Map.of("doctorId", 1, "name", "Vikram", "qualification", "MBBS, MD", "consultationFee", 500)));

        StepExecutionResult res = select.execute(ctx, doctorStep);

        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(res.message()).contains("Dr Vikram - MBBS, MD ₹500");
    }

    @Test
    void selectBuildsOptionsFromConstantInlineList() {
        SelectStepExecutor select = new SelectStepExecutor(
                null, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep genderStep = FlowStep.builder()
                .id("select_gender").type(StepType.SELECT).required(true).prompt("Select gender:")
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.CONSTANT, null, null, null, List.of("Male", "Female", "Other")))
                .saveAs("gender")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_gender");

        StepExecutionResult shown = select.execute(ctx, genderStep);
        assertThat(shown.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(shown.message()).contains("Male").contains("Female").contains("Other");

        // Pick option B -> "Female".
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "Female", Map.of()));
        StepExecutionResult picked = select.execute(ctx, genderStep);
        assertThat(picked.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("gender")).isEqualTo("Female");
    }

    @Test
    void selectJumpsBackWithMessageWhenNoOptionsAndOnEmptyGoToSet() {
        // stepOutputs me kuch seed nahi -> options empty -> GOTO (onEmptyGoTo) chale.
        SelectStepExecutor select = new SelectStepExecutor(
                null, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep dateStep = collectStep("collect_date", "date", ValueType.DATE, true, "Which date?");
        FlowStep doctorStep = FlowStep.builder()
                .id("select_doctor").type(StepType.SELECT).required(true).prompt("Choose a doctor:")
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_doctors", null))
                .display(new DisplayConfig("name", "doctorId"))
                .saveAs("doctorId")
                .emptyMessage("No doctors for that date.").onEmptyGoTo("collect_date")
                .build();
        FlowExecutionContext ctx = FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("BOOK_APPOINTMENT")
                .flowDefinition(new FlowDefinition("BOOK_APPOINTMENT", "Book", List.of(dateStep, doctorStep)))
                .currentStepId("select_doctor")
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .rawUserMessage("")
                .build();

        StepExecutionResult res = select.execute(ctx, doctorStep);

        assertThat(res.status()).isEqualTo(Status.GOTO);
        assertThat(res.targetStepId()).isEqualTo("collect_date");
        assertThat(res.message()).contains("No doctors for that date.").contains("Which date?");
    }

    @Test
    void selectAnswersQuestionFromOptionInfoAndReShowsOptions() {
        String[] capturedPrompt = new String[1];
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                capturedPrompt[0] = systemPrompt;
                return new LlmResponse("Option A has MBBS, MD (8 years); Option B has MBBS, DNB (5 years).", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep doctorStep = FlowStep.builder()
                .id("select_doctor").type(StepType.SELECT).required(true).prompt("Which doctor would you like?")
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_doctors", null))
                .display(new DisplayConfig("name", "doctorId"))
                .saveAs("doctorId")
                .infoFields(List.of("qualification", "experienceYears"))
                .build();
        FlowExecutionContext ctx = FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("BOOK_APPOINTMENT")
                .flowDefinition(new FlowDefinition("BOOK_APPOINTMENT", "Book", List.of(doctorStep)))
                .currentStepId("select_doctor")
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .interpretation(new InterpretationResult(InterpretationAction.ASK_QUESTION, "BOOK_APPOINTMENT", null, null, null, Map.of()))
                .rawUserMessage("can i get more info about both doctors so i can decide")
                .build();
        ctx.getStepOutputs().put("find_doctors", List.of(
                Map.of("doctorId", 1, "name", "Rahul Sharma", "qualification", "MBBS, MD", "experienceYears", 8),
                Map.of("doctorId", 2, "name", "Rahul Sharma", "qualification", "MBBS, DNB", "experienceYears", 5)));

        StepExecutionResult res = select.execute(ctx, doctorStep);

        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        // The grounded answer is returned, then the options are re-shown so the patient can still choose.
        assertThat(res.message()).contains("MBBS, MD").contains("Which doctor would you like?");
        // The option data (incl. infoFields) was fed to the prompt so the answer is grounded, not invented.
        assertThat(capturedPrompt[0]).contains("qualification: MBBS, MD").contains("experience years: 8");
    }

    @Test
    void selectResolvesUpFrontHintExactlyAndReAsksWhenUnavailable() {
        List<Object> specialties = List.of(Map.of("id", 3, "name", "Neurology"), Map.of("id", 5, "name", "Cardiology"));
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage) {
                return new LlmResponse("Neurology", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep chooseStep = FlowStep.builder()
                .id("select_spec").type(StepType.SELECT).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "list_specialties", null))
                .display(new DisplayConfig("name", "id"))
                .saveAs("specialtyId")
                .build();

        // Exact hint -> auto-selected, step skipped, hint consumed
        FlowExecutionContext hitCtx = emptyCtx("select_spec");
        hitCtx.getStepOutputs().put("list_specialties", specialties);
        hitCtx.getHints().put("specialtyId", "cardiology");
        StepExecutionResult hit = select.execute(hitCtx, chooseStep);
        assertThat(hit.status()).isEqualTo(Status.CONTINUE);
        assertThat(hitCtx.getCollectedSlots().get("specialtyId")).isEqualTo(5);
        assertThat(hitCtx.getHints()).doesNotContainKey("specialtyId");

        // Unavailable hint -> re-ask with the list, but the preference SURVIVES for a later retry
        FlowExecutionContext missCtx = emptyCtx("select_spec");
        missCtx.getStepOutputs().put("list_specialties", specialties);
        missCtx.getHints().put("specialtyId", "orthopedics");
        StepExecutionResult miss = select.execute(missCtx, chooseStep);
        assertThat(miss.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(miss.message()).contains("isn't available");
        assertThat(missCtx.getHints()).containsEntry("specialtyId", "orthopedics");
    }

    @Test
    void selectKeepsUnmetHintButConsumesItOnSuccess() {
        List<Object> slots = List.of("09:00:00", "14:00:00");
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String s, List<ChatTurn> h, String u) {
                return new LlmResponse("", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep timeStep = FlowStep.builder()
                .id("select_time").type(StepType.SELECT).valueType(ValueType.TIME).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "slots", null))
                .saveAs("startTime")
                .build();

        // Hint not available now -> ask, but the preference SURVIVES for a later retry
        FlowExecutionContext noneCtx = emptyCtx("select_time");
        noneCtx.getStepOutputs().put("slots", slots);
        noneCtx.getHints().put("startTime", "11am");
        StepExecutionResult none = select.execute(noneCtx, timeStep);
        assertThat(none.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(noneCtx.getHints()).containsEntry("startTime", "11am");

        // Hint available -> resolved and consumed
        FlowExecutionContext hitCtx = emptyCtx("select_time");
        hitCtx.getStepOutputs().put("slots", slots);
        hitCtx.getHints().put("startTime", "2pm");
        StepExecutionResult hit = select.execute(hitCtx, timeStep);
        assertThat(hit.status()).isEqualTo(Status.CONTINUE);
        assertThat(hitCtx.getCollectedSlots().get("startTime")).isEqualTo("14:00:00");
        assertThat(hitCtx.getHints()).doesNotContainKey("startTime");
    }

    @Test
    void selectKeepsExistingValueWhenStillAvailableElseReAsks() {
        List<Object> slots = List.of("09:00:00", "14:00:00");
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String s, List<ChatTurn> h, String u) {
                return new LlmResponse("", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep timeStep = FlowStep.builder()
                .id("select_time").type(StepType.SELECT).valueType(ValueType.TIME).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "slots", null))
                .saveAs("startTime")
                .build();

        // Existing value still in the fresh options -> kept, no re-ask
        FlowExecutionContext keepCtx = emptyCtx("select_time");
        keepCtx.getStepOutputs().put("slots", slots);
        keepCtx.getCollectedSlots().put("startTime", "14:00:00");
        StepExecutionResult kept = select.execute(keepCtx, timeStep);
        assertThat(kept.status()).isEqualTo(Status.CONTINUE);
        assertThat(keepCtx.getCollectedSlots().get("startTime")).isEqualTo("14:00:00");

        // Existing value no longer available -> dropped, re-ask
        FlowExecutionContext askCtx = emptyCtx("select_time");
        askCtx.getStepOutputs().put("slots", slots);
        askCtx.getCollectedSlots().put("startTime", "18:00:00");
        StepExecutionResult ask = select.execute(askCtx, timeStep);
        assertThat(ask.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(askCtx.getCollectedSlots()).doesNotContainKey("startTime");
    }

    @Test
    void selectDoctorKeepsOnlyDoctorsAvailableAtTheStatedTime() {
        List<Object> doctors = List.of(
                Map.of("doctorId", 1, "name", "Rahul Sharma", "slots", List.of("10:30:00", "11:00:00", "14:00:00")),
                Map.of("doctorId", 2, "name", "Rustam Ali", "slots", List.of("09:00:00", "09:30:00")));
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String s, List<ChatTurn> h, String u) {
                return new LlmResponse("", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());

        FlowStep selectDoctor = FlowStep.builder()
                .id("select_doctor").type(StepType.SELECT).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_docs", null))
                .display(new DisplayConfig("name", "doctorId")).saveAs("doctorId")
                .build();
        FlowStep selectTime = FlowStep.builder()
                .id("select_time").type(StepType.SELECT).valueType(ValueType.TIME).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_docs", null))
                .saveAs("startTime").childrenPath("slots")
                .build();

        FlowExecutionContext ctx = FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("BOOK_APPOINTMENT")
                .flowDefinition(new FlowDefinition("BOOK_APPOINTMENT", "Book", List.of(selectDoctor, selectTime)))
                .currentStepId("select_doctor")
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .rawUserMessage("").hints(new HashMap<>(Map.of("startTime", "11am")))
                .build();
        ctx.getStepOutputs().put("find_docs", doctors);

        // Only a time stated -> doctors are narrowed to those free at that time
        StepExecutionResult res = select.execute(ctx, selectDoctor);
        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(res.message()).contains("Rahul Sharma").doesNotContain("Rustam Ali");
        assertThat(res.message()).contains("available at 11am");

        // A specific doctor is also named -> honour the doctor (no time-filter), even if that doctor
        // lacks the stated time; the time is resolved later at the time step.
        FlowExecutionContext doctorCtx = FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("BOOK_APPOINTMENT")
                .flowDefinition(new FlowDefinition("BOOK_APPOINTMENT", "Book", List.of(selectDoctor, selectTime)))
                .currentStepId("select_doctor")
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .rawUserMessage("").hints(new HashMap<>(Map.of("startTime", "11am", "doctorId", "Rustam Ali")))
                .build();
        doctorCtx.getStepOutputs().put("find_docs", doctors);
        StepExecutionResult picked = select.execute(doctorCtx, selectDoctor);
        assertThat(picked.status()).isEqualTo(Status.CONTINUE);
        assertThat(doctorCtx.getCollectedSlots().get("doctorId")).isEqualTo(2);
    }

    @Test
    void selectOptionReplyResolvesTimePhraseToExactSlot() {
        SelectStepExecutor select = new SelectStepExecutor(
                new LlmService(null) {
                    @Override
                    public LlmResponse complete(String s, List<ChatTurn> h, String u) {
                        return new LlmResponse("", TokenUsage.none());
                    }
                },
                new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep timeStep = FlowStep.builder()
                .id("select_time").type(StepType.SELECT).valueType(ValueType.TIME).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "slots", null))
                .saveAs("startTime")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_time");
        ctx.setAvailableOptions(List.of(
                new OptionItem("09:00:00", "09:00:00"),
                new OptionItem("14:00:00", "14:00:00"),
                new OptionItem("16:30:00", "16:30:00")));
        // The interpreter passed the user's phrase "2pm" as optionId — not an exact slot id.
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "2pm", Map.of()));

        StepExecutionResult res = select.execute(ctx, timeStep);
        assertThat(res.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("startTime")).isEqualTo("14:00:00");
    }

    @Test
    void selectUsesLlmToPickFromOptionsWhenReplyDoesNotMatchDeterministically() {
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                return new LlmResponse("3", TokenUsage.none()); // 3rd option = 16:00:00
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep timeStep = FlowStep.builder()
                .id("select_time").type(StepType.SELECT).valueType(ValueType.TIME).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "slots", null))
                .saveAs("startTime")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_time");
        ctx.setAvailableOptions(List.of(
                new OptionItem("09:00:00", "09:00:00"),
                new OptionItem("14:00:00", "14:00:00"),
                new OptionItem("16:00:00", "16:00:00")));
        // "thodi shaam ko" - deterministic resolve nahi hota (hour nahi) -> LLM list me se chune.
        ctx.setInterpretation(new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "thodi shaam ko", Map.of()));

        StepExecutionResult res = select.execute(ctx, timeStep);
        assertThat(res.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("startTime")).isEqualTo("16:00:00");
    }

    @Test
    void selectSuggestsByKeywordWithoutCallingLlm() {
        List<Object> specialties = List.of(Map.of("id", 3, "name", "Neurology"), Map.of("id", 5, "name", "Cardiology"));
        // Agar LLM call hua to test fail - deterministic match ko bina LLM ke chalna chahiye.
        LlmService failingLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                throw new AssertionError("LLM should not be called when a keyword matches");
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                failingLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());

        FlowStep suggestStep = FlowStep.builder()
                .id("select_spec").type(StepType.SELECT).required(true)
                .mode(SelectMode.SUGGEST)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "list_specialties", null))
                .recommendation(new RecommendationConfig(
                        List.of("appointmentReason"), Map.of("Neurology", List.of("headache", "sar dard"))))
                .display(new DisplayConfig("name", "id"))
                .saveAs("specialtyId")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_spec");
        ctx.getStepOutputs().put("list_specialties", specialties);
        ctx.getCollectedSlots().put("appointmentReason", "mujhe sar dard hai");

        StepExecutionResult suggested = select.execute(ctx, suggestStep);
        assertThat(suggested.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(ctx.getPendingSuggestion()).isEqualTo(new OptionItem("3", "Neurology"));
    }

    @Test
    void explicitSpecialtyHintHonoredButSetsAdvisoryWhenSymptomImpliesAnother() {
        List<Object> specialties = List.of(
                Map.of("id", 5, "name", "Cardiology"),
                Map.of("id", 7, "name", "General Medicine"));
        SelectStepExecutor select = new SelectStepExecutor(
                null, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());
        FlowStep suggestStep = FlowStep.builder()
                .id("select_spec").type(StepType.SELECT).required(true)
                .mode(SelectMode.SUGGEST)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "list_specialties", null))
                .recommendation(new RecommendationConfig(
                        List.of("appointmentReason"), Map.of("General Medicine", List.of("stomach", "pet"))))
                .display(new DisplayConfig("name", "id"))
                .saveAs("specialtyId")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_spec");
        ctx.getStepOutputs().put("list_specialties", specialties);
        ctx.getCollectedSlots().put("appointmentReason", "stomach pain");
        ctx.getHints().put("specialtyId", "cardiology"); // patient ne explicit bola

        StepExecutionResult res = select.execute(ctx, suggestStep);
        assertThat(res.status()).isEqualTo(Status.CONTINUE);                  // explicit honored
        assertThat(ctx.getCollectedSlots().get("specialtyId")).isEqualTo(5);  // cardiology hi
        assertThat(ctx.getAdvisoryNote()).contains("General Medicine");       // soft note bhi set
    }

    @Test
    void selectHandlesChooseAndSuggestAcceptRejectAndFiltering() {
        List<Object> specialties = List.of(Map.of("id", 3, "name", "Neurology"), Map.of("id", 5, "name", "Cardiology"));
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                return new LlmResponse("Neurology", TokenUsage.none());
            }
        };
        SelectStepExecutor select = new SelectStepExecutor(
                stubLlm, new OptionMatcher(new TimeResolver(), new DateResolver()), in.healthconnect.ai.TestStubs.noOpTools());

        FlowStep suggestStep = FlowStep.builder()
                .id("select_spec").type(StepType.SELECT).required(true)
                .mode(SelectMode.SUGGEST)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "list_specialties", null))
                .recommendation(new RecommendationConfig(List.of("appointmentReason")))
                .display(new DisplayConfig("name", "id"))
                .saveAs("specialtyId")
                .build();
        FlowExecutionContext ctx = emptyCtx("select_spec");
        ctx.getStepOutputs().put("list_specialties", specialties);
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
        acceptCtx.getStepOutputs().put("list_specialties", specialties);
        acceptCtx.getCollectedSlots().put("appointmentReason", "headache");
        select.execute(acceptCtx, suggestStep);
        acceptCtx.setInterpretation(new InterpretationResult(
                InterpretationAction.ACCEPT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "3", Map.of()));
        assertThat(select.execute(acceptCtx, suggestStep).status()).isEqualTo(Status.CONTINUE);
        assertThat(acceptCtx.getCollectedSlots().get("specialtyId")).isEqualTo(3);

        // Invalid option ID -> stays on WAIT_INPUT
        FlowExecutionContext badChoiceCtx = emptyCtx("select_spec");
        badChoiceCtx.getStepOutputs().put("list_specialties", specialties);
        badChoiceCtx.setAvailableOptions(List.of(new OptionItem("5", "Cardiology")));
        badChoiceCtx.setInterpretation(new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "999", Map.of()));
        assertThat(select.execute(badChoiceCtx, suggestStep).status()).isEqualTo(Status.WAIT_INPUT);

        // Filter + childrenPath test (doctor slots)
        FilterConfig filter = new FilterConfig();
        filter.setField("doctorId");
        filter.setEquals(new DataReference(ValueSource.SLOT, "doctorId", null, null));
        FlowStep findDoctorsStep = FlowStep.builder()
                .id("find_doctors").type(StepType.TOOL).saveAs("doctors")
                .tool("find_available_doctors").inputs(Map.of()).requiresConfirmation(false)
                .build();
        FlowStep timeStep = FlowStep.builder()
                .id("select_time").type(StepType.SELECT).required(true)
                .mode(SelectMode.CHOOSE)
                .options(new OptionsConfig(OptionSource.STEP_OUTPUT, null, "find_doctors", "doctors"))
                .saveAs("startTime").filter(filter).childrenPath("slots")
                .build();
        FlowExecutionContext timeCtx = FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("BOOK_APPOINTMENT")
                .flowDefinition(new FlowDefinition("BOOK_APPOINTMENT", "Book", List.of(findDoctorsStep, timeStep)))
                .currentStepId("select_time")
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .rawUserMessage("")
                .build();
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

        FlowStep writeStep = FlowStep.builder()
                .id("book_step").type(StepType.TOOL).saveAs("booking")
                .tool("book_appointment")
                .inputs(Map.of(
                        "doctorId", new DataReference(ValueSource.SLOT, "doctorId", null, null),
                        "source", new DataReference(ValueSource.CONSTANT, null, null, "AI")))
                .requiresConfirmation(true)
                .build();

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
        FlowStep failStep = FlowStep.builder()
                .id("fail_step").type(StepType.TOOL).saveAs("out")
                .tool("fail_tool").inputs(Map.of()).requiresConfirmation(false)
                .build();
        assertThat(executor.execute(emptyCtx("fail_step"), failStep).status()).isEqualTo(Status.FAILED);
    }

    @Test
    void confirmShowsFriendlyLabelsNotIdsAndFormatsTimeAndDate() {
        ConfirmStepExecutor confirm = new ConfirmStepExecutor();
        FlowStep confirmStep = FlowStep.builder()
                .id("confirm").type(StepType.CONFIRM)
                .message("Please confirm:")
                .summary(List.of("specialtyId", "startTime", "date"))
                .build();
        FlowExecutionContext ctx = emptyCtx("confirm");
        ctx.getCollectedSlots().put("specialtyId", 1);
        ctx.putSelectionLabel("specialtyId", "Cardiology");
        ctx.getCollectedSlots().put("startTime", "11:00:00");
        ctx.getCollectedSlots().put("date", "2026-12-14");

        String msg = confirm.execute(ctx, confirmStep).message();
        assertThat(msg).contains("Specialty:").contains("Cardiology");  // label, not the id 1
        assertThat(msg).contains("11:00 AM");                           // time formatted
        assertThat(msg).contains("14 Dec 2026");                        // date formatted
        assertThat(msg).doesNotContain("specialtyId").doesNotContain("11:00:00");
    }

    @Test
    void confirmAndRespondHandlePendingAcceptDeclineAndCompletion() {
        ConfirmStepExecutor confirm = new ConfirmStepExecutor();
        RespondStepExecutor respond = new RespondStepExecutor();

        FlowStep confirmStep = FlowStep.builder()
                .id("confirm").type(StepType.CONFIRM)
                .message("Confirm booking for {{appointmentReason}}?")
                .summary(List.of("appointmentReason", "date"))
                .build();
        FlowExecutionContext ctx = emptyCtx("confirm");
        ctx.getCollectedSlots().put("appointmentReason", "headache");
        ctx.getCollectedSlots().put("date", "2026-12-06");

        // Enter confirm -> WAIT_CONFIRMATION
        StepExecutionResult waitConfirm = confirm.execute(ctx, confirmStep);
        assertThat(waitConfirm.status()).isEqualTo(Status.WAIT_CONFIRMATION);
        assertThat(ctx.isConfirmationPending()).isTrue();
        // Date is shown in a friendly format and the field key is humanised ("date" -> "Date").
        assertThat(waitConfirm.message()).contains("headache").contains("6 Dec 2026");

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
        FlowStep respondStep = FlowStep.builder()
                .id("done").type(StepType.RESPOND)
                .message("Booked for {{date}} ({{appointmentReason}}).")
                .build();
        StepExecutionResult completed = respond.execute(ctx, respondStep);
        assertThat(completed.status()).isEqualTo(Status.COMPLETED);
        assertThat(completed.message()).isEqualTo("Booked for 2026-12-06 (headache).");
    }

    @Test
    void respondRendersStepOutputObjectWithNestedListSections() {
        RespondStepExecutor respond = new RespondStepExecutor();
        FlowStep detailStep = FlowStep.builder()
                .id("show_detail").type(StepType.RESPOND)
                .fromStep("fetch_consultation")
                .message("**Diagnosis:** {diagnosis}\n**Notes:** {notes}")
                .sections(List.of(
                        new ListSection("medicines", "Medicines:", "- {medicineName} ({dosage}, {frequency})", "No medicines."),
                        new ListSection("tests", "Tests:", "- {testName}", "No tests advised.")))
                .build();
        FlowExecutionContext ctx = emptyCtx("show_detail");
        ctx.getStepOutputs().put("fetch_consultation", Map.of(
                "diagnosis", "Gastritis",
                "notes", "Avoid spicy food",
                "medicines", List.of(Map.of("medicineName", "Pantop", "dosage", "40mg", "frequency", "OD")),
                "tests", List.of()));

        StepExecutionResult res = respond.execute(ctx, detailStep);
        assertThat(res.status()).isEqualTo(Status.COMPLETED);
        assertThat(res.message())
                .contains("Diagnosis:** Gastritis")
                .contains("- Pantop (40mg, OD)")
                .contains("No tests advised.");
    }

    @Test
    void qaStepShowsDetailFirstThenAnswersGroundedThenExitsOnBas() {
        LlmService stubLlm = new LlmService(null) {
            @Override
            public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
                return new LlmResponse("Pantop acidity kam karta hai.", TokenUsage.none());
            }
        };
        QaStepExecutor qa = new QaStepExecutor(stubLlm, JsonMapper.builder().build());
        FlowStep step = FlowStep.builder()
                .id("ask").type(StepType.QA)
                .fromStep("fetch_consultation")
                .message("**Diagnosis:** {diagnosis}")
                .prompt("Kuch poochein ya bas likhein.")
                .build();
        FlowExecutionContext ctx = emptyCtx("ask");
        ctx.getStepOutputs().put("fetch_consultation", Map.of("diagnosis", "Gastritis"));

        // 1. First entry (pick turn) -> detail + prompt, waits.
        ctx.setRawUserMessage("2");
        StepExecutionResult first = qa.execute(ctx, step);
        assertThat(first.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(first.message()).contains("Gastritis").contains("bas likhein");

        // 2. A question -> grounded answer, still waiting.
        ctx.setRawUserMessage("ye medicine kis liye hai?");
        StepExecutionResult ans = qa.execute(ctx, step);
        assertThat(ans.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(ans.message()).contains("Pantop acidity");

        // 3. "bas" -> flow completes.
        ctx.setRawUserMessage("bas");
        StepExecutionResult done = qa.execute(ctx, step);
        assertThat(done.status()).isEqualTo(Status.COMPLETED);
    }
}
