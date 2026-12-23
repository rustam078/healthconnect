package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.value.ValueType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class InterpretationValidatorTest {

    private final InterpretationValidator validator = new InterpretationValidator();

    private Map<String, List<SlotDefinition>> defaultIntentCollectSlots() {
        return Map.of(
                "BOOK_APPOINTMENT", List.of(
                        new SlotDefinition("appointmentReason", ValueType.STRING),
                        new SlotDefinition("date", ValueType.DATE)
                ),
                "CANCEL_APPOINTMENT", List.of(
                        new SlotDefinition("appointmentId", ValueType.INTEGER),
                        new SlotDefinition("cancelReason", ValueType.STRING)
                ),
                "MY_APPOINTMENTS", List.of(),
                "GENERAL", List.of()
        );
    }

    private InterpreterContext idleContext(Map<String, List<SlotDefinition>> intentCollectSlots) {
        return InterpreterContext.builder()
                .allowedIntents(List.of(
                        new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("CANCEL_APPOINTMENT", "Cancel an appointment"),
                        new IntentInfo("MY_APPOINTMENTS", "View appointment history"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .intentExtractableSlots(intentCollectSlots)
                .build();
    }

    private InterpreterContext idleContextWithHints(
            Map<String, List<SlotDefinition>> collectSlots, Map<String, List<SlotDefinition>> hintSlots) {
        return InterpreterContext.builder()
                .allowedIntents(List.of(new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .intentExtractableSlots(collectSlots)
                .hintableSlots(hintSlots)
                .build();
    }

    @Test
    void keepsOnlyDeclaredHintSlotsInMentionsOnStartIntent() {
        Map<String, List<SlotDefinition>> hintSlots = Map.of(
                "BOOK_APPOINTMENT", List.of(
                        new SlotDefinition("specialtyId", ValueType.STRING),
                        new SlotDefinition("startTime", ValueType.TIME)));
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.START_INTENT, "BOOK_APPOINTMENT", null, null, null,
                Map.of("appointmentReason", "stomach pain"),
                Map.of("specialtyId", "cardiology", "startTime", "11am", "bogusField", "x"));

        InterpretationResult result = validator.validate(
                raw, idleContextWithHints(defaultIntentCollectSlots(), hintSlots));

        assertThat(result.extractedSlots()).containsExactlyEntriesOf(Map.of("appointmentReason", "stomach pain"));
        assertThat(result.mentions()).containsExactlyInAnyOrderEntriesOf(
                Map.of("specialtyId", "cardiology", "startTime", "11am"));
    }

    @Test
    void allowsChangeValueForAnAlreadyChosenSelectSlot() {
        Map<String, List<SlotDefinition>> hintSlots = Map.of(
                "BOOK_APPOINTMENT", List.of(new SlotDefinition("doctorId", ValueType.STRING)));
        InterpreterContext ctx = InterpreterContext.builder()
                .activeIntent("BOOK_APPOINTMENT").currentStepId("confirm_appointment")
                .currentStepType(StepType.CONFIRM).confirmationPending(true)
                .allowedIntents(List.of(new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .declaredSlots(Set.of("doctorId")).intentExtractableSlots(defaultIntentCollectSlots())
                .collectedSlots(Map.of("doctorId", 12)).hintableSlots(hintSlots)
                .build();
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "doctorId", "Rustam Ali", null, Map.of());

        InterpretationResult result = validator.validate(raw, ctx);

        assertThat(result.action()).isEqualTo(InterpretationAction.CHANGE_VALUE);
        assertThat(result.slot()).isEqualTo("doctorId");
        assertThat(result.value()).isEqualTo("Rustam Ali");
    }

    @Test
    void allowsValueLessChangeToReopenASelectSlot() {
        Map<String, List<SlotDefinition>> hintSlots = Map.of(
                "BOOK_APPOINTMENT", List.of(new SlotDefinition("doctorId", ValueType.STRING)));
        InterpreterContext ctx = InterpreterContext.builder()
                .activeIntent("BOOK_APPOINTMENT").currentStepId("confirm_appointment")
                .currentStepType(StepType.CONFIRM).confirmationPending(true)
                .allowedIntents(List.of(new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .declaredSlots(Set.of("doctorId")).intentExtractableSlots(defaultIntentCollectSlots())
                .collectedSlots(Map.of("doctorId", 12)).hintableSlots(hintSlots)
                .build();
        // "change the doctor" with no new name yet -> value null, still a valid re-open request.
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "doctorId", null, null, Map.of());

        InterpretationResult result = validator.validate(raw, ctx);

        assertThat(result.action()).isEqualTo(InterpretationAction.CHANGE_VALUE);
        assertThat(result.slot()).isEqualTo("doctorId");
        assertThat(result.value()).isNull();
    }

    @Test
    void allowsChangeToResetTheSelectStepCurrentlyBeingChosen() {
        Map<String, List<SlotDefinition>> hintSlots = Map.of(
                "BOOK_APPOINTMENT", List.of(new SlotDefinition("doctorId", ValueType.STRING)));
        InterpreterContext ctx = InterpreterContext.builder()
                .activeIntent("BOOK_APPOINTMENT").currentStepId("select_doctor")
                .currentStepType(StepType.SELECT).expectedSlot("doctorId")
                .availableOptions(List.of(new OptionItem("1", "Rahul Sharma"), new OptionItem("2", "Rahul Sharma")))
                .allowedIntents(List.of(new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .declaredSlots(Set.of("doctorId")).intentExtractableSlots(defaultIntentCollectSlots())
                .hintableSlots(hintSlots)
                .build();
        // "show me other doctors" while still choosing -> CHANGE_VALUE for doctorId, before it has been set.
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "doctorId", null, null, Map.of());

        InterpretationResult result = validator.validate(raw, ctx);

        assertThat(result.action()).isEqualTo(InterpretationAction.CHANGE_VALUE);
        assertThat(result.slot()).isEqualTo("doctorId");
        assertThat(result.value()).isNull();
    }

    private InterpreterContext activeBookContext(
            StepType stepType,
            String expectedSlot,
            boolean confirmationPending,
            OptionItem pendingSuggestion,
            Map<String, Object> collectedSlots
    ) {
        return InterpreterContext.builder()
                .activeIntent("BOOK_APPOINTMENT").currentStepId("step_1")
                .currentStepType(stepType).expectedSlot(expectedSlot)
                .availableOptions(List.of(new OptionItem("10", "Cardiology"), new OptionItem("20", "Neurology")))
                .pendingSuggestion(pendingSuggestion).confirmationPending(confirmationPending)
                .allowedIntents(List.of(
                        new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("CANCEL_APPOINTMENT", "Cancel an appointment"),
                        new IntentInfo("MY_APPOINTMENTS", "View appointment history"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .declaredSlots(Set.of("appointmentReason", "date", "specialtyId", "doctors", "doctorId", "booking"))
                .intentExtractableSlots(defaultIntentCollectSlots())
                .collectedSlots(collectedSlots)
                .build();
    }

    @Test
    void acceptsValidStartIntentWithEnabledIntentAndCollectSlots() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.START_INTENT, "book_appointment", null, null, null,
                Map.of("appointmentReason", "headache", "date", "today", "inventedSlot", "foo"));
        InterpretationResult result = validator.validate(raw, idleContext(defaultIntentCollectSlots()));
        assertThat(result.action()).isEqualTo(InterpretationAction.START_INTENT);
        assertThat(result.intent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(result.extractedSlots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("appointmentReason", "headache", "date", "today"));
    }

    @Test
    void rejectsSelectAndToolSaveAsFieldsOnStartIntent() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.START_INTENT, "BOOK_APPOINTMENT", null, null, null,
                Map.of(
                        "appointmentReason", "headache",
                        "specialtyId", "10",
                        "doctorId", "55",
                        "doctors", "list",
                        "booking", "done"
                ));
        InterpretationResult result = validator.validate(raw, idleContext(defaultIntentCollectSlots()));
        assertThat(result.action()).isEqualTo(InterpretationAction.START_INTENT);
        assertThat(result.extractedSlots()).containsExactlyEntriesOf(Map.of("appointmentReason", "headache"));
    }

    @Test
    void rejectsOtherIntentsSlotsOnStartIntent() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.START_INTENT, "BOOK_APPOINTMENT", null, null, null,
                Map.of("appointmentReason", "headache", "appointmentId", "42", "cancelReason", "busy"));
        InterpretationResult result = validator.validate(raw, idleContext(defaultIntentCollectSlots()));
        assertThat(result.extractedSlots()).containsExactlyEntriesOf(Map.of("appointmentReason", "headache"));
    }

    @Test
    void rejectsUnknownOrDisabledIntent() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.START_INTENT, "DISABLED_OR_UNKNOWN", null, null, null, Map.of());
        InterpretationValidator.ValidationOutcome outcome =
                validator.validateDetailed(raw, idleContext(defaultIntentCollectSlots()));
        assertThat(outcome.valid()).isFalse();
        assertThat(outcome.error()).isNotBlank();
        assertThat(outcome.result().action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void rejectsNonGeneralIntentWithoutFlowEntryEvenIfPresentInAllowedIntents() {
        InterpreterContext inconsistentCtx = InterpreterContext.builder()
                .allowedIntents(List.of(
                        new IntentInfo("MY_APPOINTMENTS", "View appointments"),
                        new IntentInfo("GENERAL", "General")))
                .intentExtractableSlots(Map.of("GENERAL", List.of()))
                .build();
        InterpretationResult startNoFlow = new InterpretationResult(
                InterpretationAction.START_INTENT, "MY_APPOINTMENTS", null, null, null, Map.of());
        InterpretationValidator.ValidationOutcome outcome = validator.validateDetailed(startNoFlow, inconsistentCtx);
        assertThat(outcome.valid()).isFalse();
        assertThat(outcome.result().action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void rejectsArbitraryExtractedSlotWhenIntentHasNoActiveFlowOrCollectSlots() {
        InterpretationResult generalRaw = new InterpretationResult(
                InterpretationAction.START_INTENT, "GENERAL", null, null, null,
                Map.of("appointmentReason", "headache", "arbitrarySlot", "evilValue"));
        InterpretationResult generalResult = validator.validate(generalRaw, idleContext(defaultIntentCollectSlots()));
        assertThat(generalResult.action()).isEqualTo(InterpretationAction.START_INTENT);
        assertThat(generalResult.intent()).isEqualTo("GENERAL");
        assertThat(generalResult.extractedSlots()).isEmpty();

        InterpretationResult emptyMapResult = validator.validate(
                new InterpretationResult(InterpretationAction.START_INTENT, "BOOK_APPOINTMENT", null, null, null,
                        Map.of("appointmentReason", "headache")),
                idleContext(Map.of()));
        assertThat(emptyMapResult.extractedSlots()).isEmpty();
    }

    @Test
    void rejectsStartIntentWhenFlowIsAlreadyActive() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.START_INTENT, "MY_APPOINTMENTS", null, null, null, Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "date", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void switchIntentUsesTargetIntentCollectSlotsAndRejectsPreviousIntentSlots() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.SWITCH_INTENT, "cancel_appointment", null, null, null,
                Map.of(
                        "appointmentId", "123",
                        "cancelReason", "rescheduling",
                        "appointmentReason", "headache",
                        "date", "today"
                ));
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "date", false, null, Map.of("appointmentReason", "headache")));
        assertThat(result.action()).isEqualTo(InterpretationAction.SWITCH_INTENT);
        assertThat(result.intent()).isEqualTo("CANCEL_APPOINTMENT");
        assertThat(result.extractedSlots()).containsExactlyInAnyOrderEntriesOf(
                Map.of("appointmentId", "123", "cancelReason", "rescheduling"));
    }

    @Test
    void acceptsValidProvideInputForExpectedSlot() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "date", "tomorrow", null, Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "date", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.PROVIDE_INPUT);
        assertThat(result.slot()).isEqualTo("date");
        assertThat(result.value()).isEqualTo("tomorrow");
    }

    @Test
    void capturesHintMentionNamedAlongsideAProvideInputAnswer() {
        Map<String, List<SlotDefinition>> hintSlots = Map.of(
                "BOOK_APPOINTMENT", List.of(new SlotDefinition("startTime", ValueType.TIME)));
        InterpreterContext ctx = InterpreterContext.builder()
                .activeIntent("BOOK_APPOINTMENT").currentStepId("collect_date")
                .currentStepType(StepType.COLLECT).expectedSlot("date")
                .allowedIntents(List.of(new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .declaredSlots(Set.of("date")).intentExtractableSlots(defaultIntentCollectSlots())
                .hintableSlots(hintSlots)
                .build();
        // "tomorrow at 10am" answers the date but also names a time for a later HINT slot.
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "date", "tomorrow", null,
                Map.of(), Map.of("startTime", "10am", "bogusField", "x"));

        InterpretationResult result = validator.validate(raw, ctx);

        assertThat(result.action()).isEqualTo(InterpretationAction.PROVIDE_INPUT);
        assertThat(result.value()).isEqualTo("tomorrow");
        assertThat(result.mentions()).containsExactlyInAnyOrderEntriesOf(Map.of("startTime", "10am"));
    }

    @Test
    void rejectsWrongSlotForProvideInputEvenIfDeclaredElsewhere() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "appointmentReason", "headache", null, Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "date", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void rejectsProvideInputWhenStepIsNotCollect() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "date", "tomorrow", null, Map.of());
        assertThat(validator.validate(raw, activeBookContext(StepType.SELECT, "date", false, null, Map.of())).action())
                .isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(raw, activeBookContext(StepType.TOOL, "date", false, null, Map.of())).action())
                .isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(raw, activeBookContext(StepType.CONFIRM, "date", true, null, Map.of())).action())
                .isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void rejectsProvideInputAndChangeValueTargetingSaveAsToolOrSelectFields() {
        InterpreterContext ctxWithSaveAsCollected = activeBookContext(
                StepType.COLLECT, "specialtyId", false, null,
                Map.of("appointmentReason", "headache", "doctors", "list", "specialtyId", "10"));

        InterpretationResult provideSaveAs = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "specialtyId", "10", null, Map.of());
        InterpretationResult changeToolSaveAs = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "doctors", "other", null, Map.of());
        InterpretationResult changeSelectSaveAs = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "specialtyId", "20", null, Map.of());

        assertThat(validator.validate(provideSaveAs, ctxWithSaveAsCollected).action())
                .isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(changeToolSaveAs, ctxWithSaveAsCollected).action())
                .isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(changeSelectSaveAs, ctxWithSaveAsCollected).action())
                .isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void rejectsNullOrBlankValueForProvideInput() {
        InterpretationResult nullValue = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "date", null, null, Map.of());
        InterpretationResult blankValue = new InterpretationResult(
                InterpretationAction.PROVIDE_INPUT, "BOOK_APPOINTMENT", "date", "   ", null, Map.of());
        InterpreterContext ctx = activeBookContext(StepType.COLLECT, "date", false, null, Map.of());

        assertThat(validator.validate(nullValue, ctx).action()).isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(blankValue, ctx).action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void acceptsValidChangeValueForAlreadyCollectedSlot() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "date", "next Monday", null, Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "specialtyId", false, null, Map.of("date", "today")));
        assertThat(result.action()).isEqualTo(InterpretationAction.CHANGE_VALUE);
        assertThat(result.slot()).isEqualTo("date");
        assertThat(result.value()).isEqualTo("next Monday");
    }

    @Test
    void rejectsChangeValueForUncollectedSlot() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "date", "tomorrow", null, Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "appointmentReason", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void acceptsValueLessChangeValueAsAReopenRequest() {
        // A null/blank value now means "re-open this slot" (show it again), not a rejection.
        InterpreterContext ctx = activeBookContext(
                StepType.COLLECT, "specialtyId", false, null, Map.of("date", "today"));
        InterpretationResult nullVal = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "date", null, null, Map.of());
        InterpretationResult blankVal = new InterpretationResult(
                InterpretationAction.CHANGE_VALUE, "BOOK_APPOINTMENT", "date", "  ", null, Map.of());

        assertThat(validator.validate(nullVal, ctx).action()).isEqualTo(InterpretationAction.CHANGE_VALUE);
        assertThat(validator.validate(nullVal, ctx).value()).isNull();
        assertThat(validator.validate(blankVal, ctx).action()).isEqualTo(InterpretationAction.CHANGE_VALUE);
        assertThat(validator.validate(blankVal, ctx).value()).isNull();
    }

    @Test
    void acceptsValidSelectOptionDuringSelectStep() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "20", Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.SELECT, "specialtyId", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.SELECT_OPTION);
        assertThat(result.optionId()).isEqualTo("20");
    }

    @Test
    void resolvesSelectOptionByDisplayLetterPosition() {
        // Options are shown to the user as A, B, ... ; a lone letter reply selects by that position.
        InterpreterContext ctx = activeBookContext(StepType.SELECT, "specialtyId", false, null, Map.of());
        InterpretationResult upper = new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "B", Map.of());
        InterpretationResult lower = new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "a", Map.of());

        assertThat(validator.validate(upper, ctx).optionId()).isEqualTo("20");
        assertThat(validator.validate(lower, ctx).optionId()).isEqualTo("10");
    }

    @Test
    void passesUnmatchedOptionReferenceThroughForTheExecutorToResolve() {
        // A value like "2pm" is neither an exact id nor a letter: the validator passes it through so the
        // step executor can resolve it (e.g. via the time matcher) or re-prompt if it is truly unknown.
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "2pm", Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.SELECT, "specialtyId", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.SELECT_OPTION);
        assertThat(result.optionId()).isEqualTo("2pm");
    }

    @Test
    void rejectsSelectOptionWhenStepIsNotSelect() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.SELECT_OPTION, "BOOK_APPOINTMENT", null, null, "20", Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "date", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void resolvesSuggestionUsingServerSidePendingSuggestion() {
        InterpretationResult acceptSpoofed = new InterpretationResult(
                InterpretationAction.ACCEPT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "999", Map.of());
        InterpretationResult rejectSpoofed = new InterpretationResult(
                InterpretationAction.REJECT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "888", Map.of());
        InterpreterContext ctx = activeBookContext(
                StepType.SELECT, "specialtyId", false, new OptionItem("10", "Cardiology"), Map.of());

        InterpretationResult accepted = validator.validate(acceptSpoofed, ctx);
        InterpretationResult rejected = validator.validate(rejectSpoofed, ctx);

        assertThat(accepted.action()).isEqualTo(InterpretationAction.ACCEPT_SUGGESTION);
        assertThat(accepted.optionId()).isEqualTo("10");
        assertThat(rejected.action()).isEqualTo(InterpretationAction.REJECT_SUGGESTION);
        assertThat(rejected.optionId()).isEqualTo("10");
    }

    @Test
    void capturesHintMentionWhenAcceptingASuggestion() {
        Map<String, List<SlotDefinition>> hintSlots = Map.of(
                "BOOK_APPOINTMENT", List.of(new SlotDefinition("startTime", ValueType.TIME)));
        InterpreterContext ctx = InterpreterContext.builder()
                .activeIntent("BOOK_APPOINTMENT").currentStepId("select_specialty")
                .currentStepType(StepType.SELECT).expectedSlot("specialtyId")
                .availableOptions(List.of(new OptionItem("10", "Cardiology")))
                .pendingSuggestion(new OptionItem("30", "Dermatology"))
                .allowedIntents(List.of(new IntentInfo("BOOK_APPOINTMENT", "Book an appointment"),
                        new IntentInfo("GENERAL", "General hospital questions")))
                .declaredSlots(Set.of("specialtyId")).intentExtractableSlots(defaultIntentCollectSlots())
                .hintableSlots(hintSlots)
                .build();
        // "ok go ahead, book it for tomorrow at 10am" accepts Dermatology AND names a date (COLLECT slot)
        // plus a time (HINT slot) for later steps.
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.ACCEPT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "999",
                Map.of("date", "tomorrow"), Map.of("startTime", "10am"));

        InterpretationResult result = validator.validate(raw, ctx);

        assertThat(result.action()).isEqualTo(InterpretationAction.ACCEPT_SUGGESTION);
        assertThat(result.optionId()).isEqualTo("30");
        assertThat(result.extractedSlots()).containsExactlyInAnyOrderEntriesOf(Map.of("date", "tomorrow"));
        assertThat(result.mentions()).containsExactlyInAnyOrderEntriesOf(Map.of("startTime", "10am"));
    }

    @Test
    void rejectsSuggestionAcceptAndRejectWithoutPendingSuggestion() {
        InterpreterContext ctx = activeBookContext(StepType.SELECT, "specialtyId", false, null, Map.of());
        InterpretationResult accept = new InterpretationResult(
                InterpretationAction.ACCEPT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "10", Map.of());
        InterpretationResult reject = new InterpretationResult(
                InterpretationAction.REJECT_SUGGESTION, "BOOK_APPOINTMENT", null, null, "10", Map.of());

        assertThat(validator.validate(accept, ctx).action()).isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(reject, ctx).action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void acceptsConfirmationOnlyOnPendingConfirmStep() {
        InterpretationResult confirm = new InterpretationResult(
                InterpretationAction.CONFIRM_ACTION, "BOOK_APPOINTMENT", null, null, null, Map.of());
        InterpretationResult decline = new InterpretationResult(
                InterpretationAction.DECLINE_ACTION, "BOOK_APPOINTMENT", null, null, null, Map.of());

        InterpreterContext confirmPendingCtx = activeBookContext(StepType.CONFIRM, null, true, null, Map.of());
        assertThat(validator.validate(confirm, confirmPendingCtx).action())
                .isEqualTo(InterpretationAction.CONFIRM_ACTION);
        assertThat(validator.validate(decline, confirmPendingCtx).action())
                .isEqualTo(InterpretationAction.DECLINE_ACTION);
    }

    @Test
    void rejectsConfirmationWhenNotPendingOrNotConfirmStep() {
        InterpretationResult confirm = new InterpretationResult(
                InterpretationAction.CONFIRM_ACTION, "BOOK_APPOINTMENT", null, null, null, Map.of());

        InterpreterContext notPendingCtx = activeBookContext(StepType.CONFIRM, null, false, null, Map.of());
        InterpreterContext wrongStepCtx = activeBookContext(StepType.COLLECT, "date", true, null, Map.of());

        assertThat(validator.validate(confirm, notPendingCtx).action()).isEqualTo(InterpretationAction.UNKNOWN);
        assertThat(validator.validate(confirm, wrongStepCtx).action()).isEqualTo(InterpretationAction.UNKNOWN);
    }

    @Test
    void clearsValueForAskQuestion() {
        InterpretationResult raw = new InterpretationResult(
                InterpretationAction.ASK_QUESTION, "BOOK_APPOINTMENT", null, "paraphrased", null, Map.of());
        InterpretationResult result = validator.validate(
                raw, activeBookContext(StepType.COLLECT, "date", false, null, Map.of()));
        assertThat(result.action()).isEqualTo(InterpretationAction.ASK_QUESTION);
        assertThat(result.value()).isNull();
    }
}
