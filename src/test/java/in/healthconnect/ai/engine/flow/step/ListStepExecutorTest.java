package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.StepExecutionResult.Status;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.intent.flow.config.DisplayConfig;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.tool.dto.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ListStepExecutorTest {

    // Three appointments; the port pages them using the LIST step's page/size inputs.
    private static final List<Map<String, Object>> ALL = List.of(
            appt(1, "2026-12-16", "Rustam Ali", "SCHEDULED"),
            appt(2, "2026-12-15", "Vikram Singh", "SCHEDULED"),
            appt(3, "2026-11-30", "Rahul Sharma", "COMPLETED"));

    private static Map<String, Object> appt(int id, String date, String doctor, String status) {
        return Map.of("id", id, "appointmentDate", date, "doctorName", doctor, "status", status);
    }

    private ToolExecutionPort pagingPort() {
        return (name, inputs, confirmed) -> {
            int page = ((Number) inputs.get("page")).intValue();
            int size = ((Number) inputs.get("size")).intValue();
            int from = page * size;
            List<Map<String, Object>> slice = from >= ALL.size()
                    ? List.of()
                    : ALL.subList(from, Math.min(from + size, ALL.size()));
            return new ToolResult(true, slice, "ok");
        };
    }

    private FlowStep listStep() {
        return FlowStep.builder()
                .id("list_appointments").type(StepType.LIST)
                .display(new DisplayConfig("doctorName", "id", "{appointmentDate} Dr {doctorName} ({status})"))
                .saveAs("selectedAppointmentId")
                .tool("get_my_appointments")
                .message("Yeh rahe aapke appointments:")
                .emptyMessage("Koi appointment nahi.")
                .pageSize(2)
                .build();
    }

    private FlowExecutionContext ctxFor(String rawMessage) {
        return FlowExecutionContext.builder()
                .conversationId(1).userRef("user-1").activeIntent("MY_APPOINTMENTS")
                .flowDefinition(new FlowDefinition("MY_APPOINTMENTS", "My Appointments", List.of()))
                .currentStepId("list_appointments")
                .collectedSlots(new HashMap<>()).stepOutputs(new HashMap<>())
                .rawUserMessage(rawMessage)
                .build();
    }

    @Test
    void firstEntryRendersPageOneWithNumbersAndMoreFooter() {
        ListStepExecutor list = new ListStepExecutor(pagingPort());

        StepExecutionResult res = list.execute(ctxFor("mere appointments dikhao"), listStep());

        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(res.message())
                .contains("**1.**").contains("Rustam Ali")
                .contains("**2.**").contains("Vikram Singh")
                .contains("more")                 // page is full (2 == size) -> there may be more
                .doesNotContain("Rahul Sharma");  // page 2 item not shown yet
    }

    @Test
    void moreAdvancesToTheNextPage() {
        ListStepExecutor list = new ListStepExecutor(pagingPort());
        FlowExecutionContext ctx = ctxFor("more");

        StepExecutionResult res = list.execute(ctx, listStep());

        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(res.message()).contains("Rahul Sharma").doesNotContain("more"); // last page, nothing more
        assertThat(ctx.getCollectedSlots().get("__list_page__list_appointments")).isEqualTo(1);
    }

    @Test
    void aNumberPicksThatItemSavesIdAndContinues() {
        ListStepExecutor list = new ListStepExecutor(pagingPort());
        FlowExecutionContext ctx = ctxFor("2");

        StepExecutionResult res = list.execute(ctx, listStep());

        assertThat(res.status()).isEqualTo(Status.CONTINUE);
        assertThat(ctx.getCollectedSlots().get("selectedAppointmentId")).isEqualTo(2);
        assertThat(String.valueOf(ctx.getCollectedSlots().get("__label__selectedAppointmentId")))
                .contains("Vikram Singh");
    }

    @Test
    void outOfRangeNumberReAsksWithoutAdvancing() {
        ListStepExecutor list = new ListStepExecutor(pagingPort());

        StepExecutionResult res = list.execute(ctxFor("9"), listStep());

        assertThat(res.status()).isEqualTo(Status.WAIT_INPUT);
        assertThat(res.message()).contains("nahi mila");
    }

    @Test
    void completesWithEmptyMessageWhenNoAppointments() {
        ToolExecutionPort emptyPort = (n, i, c) -> new ToolResult(true, List.of(), "ok");
        ListStepExecutor list = new ListStepExecutor(emptyPort);

        StepExecutionResult res = list.execute(ctxFor("dikhao"), listStep());

        assertThat(res.status()).isEqualTo(Status.COMPLETED);
        assertThat(res.message()).contains("Koi appointment nahi.");
    }
}
