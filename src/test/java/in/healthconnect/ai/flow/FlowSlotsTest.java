package in.healthconnect.ai.flow;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// Unit test for the revision helpers: key lookup and downstream clearing. Pure - no Spring.
class FlowSlotsTest {

    private static final FlowStep[] STEPS = {
            ask("symptom"), suggest("specialtyId"), ask("date"),
            tool("find_available_doctors", "doctors"),
            choose("doctorId", "doctorName", "pickedDoctor"), choose("startTime", null, null),
            confirm(), tool("book_appointment", "booking"), say(),
    };

    @Test
    void findsTheStepThatOwnsAKey() {
        assertThat(FlowSlots.indexOfStepKey(STEPS, "doctorId")).isEqualTo(4);
        assertThat(FlowSlots.indexOfStepKey(STEPS, "date")).isEqualTo(2);
        assertThat(FlowSlots.indexOfStepKey(STEPS, "booking")).isEqualTo(7);
        assertThat(FlowSlots.indexOfStepKey(STEPS, "nope")).isEqualTo(-1);
    }

    @Test
    void findsNearestUpstreamSlotStepToReask() {
        // doctorId (4) -> nearest earlier slot step is date (2); startTime (5) -> doctorId (4).
        assertThat(FlowSlots.previousSlotStepIndex(STEPS, 4)).isEqualTo(2);
        assertThat(FlowSlots.previousSlotStepIndex(STEPS, 5)).isEqualTo(4);
        // before the first slot step there is none.
        assertThat(FlowSlots.previousSlotStepIndex(STEPS, 0)).isEqualTo(-1);
    }

    @Test
    void clearingFromDoctorKeepsUpstreamAndClearsDownstream() {
        Map<String, Object> slots = new LinkedHashMap<>(Map.of(
                "symptom", "headache", "specialtyId", 1, "date", "2026-11-27",
                "doctors", "x", "doctorId", 2, "doctorName", "Priya", "pickedDoctor", "obj",
                "startTime", "12:30", "__confirmed", "true"));
        slots.put("__sources", new LinkedHashMap<>(Map.of("doctorId", "user", "symptom", "prompt")));

        FlowSlots.clearFrom(STEPS, slots, FlowSlots.indexOfStepKey(STEPS, "doctorId"));

        // upstream kept
        assertThat(slots).containsKeys("symptom", "specialtyId", "date", "doctors");
        // doctor + everything after it gone (incl. label/pick, time, confirm)
        assertThat(slots).doesNotContainKeys(
                "doctorId", "doctorName", "pickedDoctor", "startTime", "__confirmed", "booking");
        // the cleared slot's source entry is removed too; the kept one stays
        @SuppressWarnings("unchecked")
        Map<String, Object> sources = (Map<String, Object>) slots.get("__sources");
        assertThat(sources).doesNotContainKey("doctorId").containsKey("symptom");
    }

    // ---- tiny FlowStep factories ----
    private static FlowStep ask(String slot) {
        return new FlowStep("ASK", slot, slot + "?", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static FlowStep suggest(String slot) {
        return new FlowStep("SUGGEST", slot, slot + "?", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
    }

    private static FlowStep choose(String slot, String labelInto, String pickInto) {
        return new FlowStep("CHOOSE", slot, slot + "?", null, null, null, null, null, null, null, null,
                labelInto, pickInto, null, null, null, null, null);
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
