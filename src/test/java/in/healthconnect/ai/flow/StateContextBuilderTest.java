package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// Unit test for the lean state_context the admin/debug view reads. Pure - no Spring context needed.
class StateContextBuilderTest {

    private final StateContextBuilder builder = new StateContextBuilder();

    @Test
    void showsFilledMissingAndAwaiting() {
        AiFlowRun run = new AiFlowRun();
        run.setQuestion("sar me dard, consultant chaiye today");
        run.setIntentName("book_appointment");
        run.setStatus("AWAITING");
        run.setCurrentStep(1);
        run.setAwaitingSlot("specialtyId");
        run.setAwaitingType("SUGGEST");

        FlowStep[] steps = {
                ask("symptom"), suggest("specialtyId"), ask("date"),
                tool("find_available_doctors", "doctors"),
                choose("doctorId"), choose("startTime"),
                confirm(), tool("book_appointment", "booking"), say(),
        };
        Map<String, Object> slots = new LinkedHashMap<>();
        slots.put("symptom", "headache");
        slots.put("date", "2026-11-27");

        Map<String, Object> ctx = builder.build(run, steps, slots);

        assertThat(ctx.get("intent")).isEqualTo("book_appointment");
        assertThat(ctx.get("trigger")).isEqualTo("sar me dard, consultant chaiye today");
        assertThat(ctx.get("status")).isEqualTo("AWAITING");

        @SuppressWarnings("unchecked")
        Map<String, Object> awaiting = (Map<String, Object>) ctx.get("awaiting");
        assertThat(awaiting).containsEntry("key", "specialtyId")
                .containsEntry("type", "SUGGEST").containsEntry("index", 1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) ctx.get("steps");
        assertThat(views).hasSize(9);
        assertThat(views.get(0)).containsEntry("key", "symptom")
                .containsEntry("status", "DONE").containsEntry("value", "headache");
        assertThat(views.get(1)).containsEntry("key", "specialtyId").containsEntry("status", "PENDING");

        @SuppressWarnings("unchecked")
        List<String> missing = (List<String>) ctx.get("missing");
        assertThat(missing).containsExactly(
                "specialtyId", "doctors", "doctorId", "startTime", "__confirmed", "booking");
    }

    @Test
    void showsToolFailureAsFailedWithErrorOnThatStep() {
        AiFlowRun run = new AiFlowRun();
        run.setStatus("AWAITING");
        FlowStep[] steps = {tool("book_appointment", "booking")};
        Map<String, Object> slots = new LinkedHashMap<>();
        slots.put("__errors", Map.of("booking", "slot already taken"));

        Map<String, Object> ctx = builder.build(run, steps, slots);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) ctx.get("steps");
        assertThat(views.get(0)).containsEntry("key", "booking")
                .containsEntry("status", "FAILED").containsEntry("error", "slot already taken");
        // A failed step is visible but not listed as a plain "missing" (pending) input.
        @SuppressWarnings("unchecked")
        List<String> missing = (List<String>) ctx.get("missing");
        assertThat(missing).doesNotContain("booking");
    }

    @Test
    void tagsSourcePromptUserAndTool() {
        AiFlowRun run = new AiFlowRun();
        run.setStatus("AWAITING");
        FlowStep[] steps = {ask("symptom"), ask("date"), tool("find_available_doctors", "doctors")};
        Map<String, Object> slots = new LinkedHashMap<>();
        slots.put("symptom", "headache");
        slots.put("date", "2026-11-27");
        slots.put("doctors", List.of(Map.of("id", 1)));
        slots.put("__sources", Map.of("symptom", "prompt", "date", "user"));

        Map<String, Object> ctx = builder.build(run, steps, slots);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) ctx.get("steps");
        assertThat(views.get(0)).containsEntry("key", "symptom").containsEntry("source", "prompt");
        assertThat(views.get(1)).containsEntry("key", "date").containsEntry("source", "user");
        assertThat(views.get(2)).containsEntry("key", "doctors").containsEntry("source", "tool");
    }

    @Test
    void summarisesListValueInsteadOfDumpingIt() {
        AiFlowRun run = new AiFlowRun();
        run.setStatus("STARTED");
        FlowStep[] steps = {tool("find_available_doctors", "doctors")};
        Map<String, Object> slots = new LinkedHashMap<>();
        slots.put("doctors", List.of(Map.of("id", 1), Map.of("id", 2)));

        Map<String, Object> ctx = builder.build(run, steps, slots);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> views = (List<Map<String, Object>>) ctx.get("steps");
        assertThat(views.get(0)).containsEntry("status", "DONE").containsEntry("value", "2 items");
    }

    // ---- tiny FlowStep factories (only the fields the builder reads matter) ----

    private static FlowStep ask(String slot) {
        return new FlowStep("ASK", slot, slot + "?", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static FlowStep suggest(String slot) {
        return new FlowStep("SUGGEST", slot, slot + "?", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static FlowStep choose(String slot) {
        return new FlowStep("CHOOSE", slot, slot + "?", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static FlowStep tool(String name, String saveAs) {
        return new FlowStep("TOOL", null, null, name, null, saveAs, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static FlowStep confirm() {
        return new FlowStep("CONFIRM", null, null, null, null, null, null, null, null, null, null,
                null, null, "Confirm?", null, null, null, null);
    }

    private static FlowStep say() {
        return new FlowStep("SAY", null, null, null, null, null, "Done.", null, null, null, null,
                null, null, null, null, null, null, null);
    }
}
