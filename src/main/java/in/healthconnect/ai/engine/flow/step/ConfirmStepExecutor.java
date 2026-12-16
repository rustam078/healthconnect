package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.support.Placeholders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Executes {@link StepType#CONFIRM} steps: presents a summary, persists pending confirmation,
 * and advances only on an explicit {@link InterpretationAction#CONFIRM_ACTION}.
 */
@Component
public class ConfirmStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(ConfirmStepExecutor.class);

    @Override
    public StepType supportedType() {
        return StepType.CONFIRM;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        InterpretationResult interp = context.getInterpretation();
        if (interp != null && context.isConfirmationPending()) {
            if (interp.action() == InterpretationAction.CONFIRM_ACTION) {
                log.info("[STEP:CONFIRM] step={} patient CONFIRMED", step.id());
                context.setConfirmationPending(false);
                context.setPendingConfirmation(Map.of());
                context.setConfirmationGrantedForTurn(true);
                context.consumeTurnInterpretation();
                return StepExecutionResult.nextStep();
            }
            if (interp.action() == InterpretationAction.DECLINE_ACTION) {
                log.info("[STEP:CONFIRM] step={} patient DECLINED", step.id());
                context.setConfirmationPending(false);
                context.setPendingConfirmation(Map.of());
                context.setConfirmationGrantedForTurn(false);
                context.consumeTurnInterpretation();
                return StepExecutionResult.waitInput(
                        "Okay, I have not proceeded with that action. Please let me know what you'd like to change or say cancel to stop."
                );
            }
        }

        Map<String, Object> summaryMap = new LinkedHashMap<>();
        StringBuilder lines = new StringBuilder();
        if (step.summary() != null) {
            for (String key : step.summary()) {
                if (context.getCollectedSlots().get(key) == null) {
                    continue;
                }
                String shown = displayText(context.displayValue(key));
                summaryMap.put(fieldLabel(key), shown);
                lines.append("\n- **").append(fieldLabel(key)).append(":** ").append(shown);
            }
        }

        String header = (step.message() != null && !step.message().isBlank())
                ? Placeholders.fill(step.message(), context.getCollectedSlots())
                : "Please confirm the details below before proceeding:";

        // Soft advisory (explicit specialty vs symptom) - non-blocking, booking rukti nahi.
        String advisory = context.getAdvisoryNote();
        String advisoryLine = (advisory != null && !advisory.isBlank()) ? advisory + "\n\n" : "";

        StringBuilder sb = new StringBuilder(advisoryLine).append(header).append(lines)
                .append("\n\nReply **yes** to confirm or **no** to decline.");

        context.setConfirmationPending(true);
        context.setPendingConfirmation(summaryMap);
        context.setConfirmationGrantedForTurn(false);
        log.info("[STEP:CONFIRM] step={} awaiting confirmation summaryKeys={}", step.id(), summaryMap.keySet());
        return StepExecutionResult.waitConfirmation(sb.toString());
    }

    // Turn a slot key into a human label: drop a trailing "Id", split camelCase, capitalise ("startTime" -> "Start Time").
    private String fieldLabel(String key) {
        String base = key.replaceAll("(?i)id$", "");
        String spaced = base.replaceAll("([a-z0-9])([A-Z])", "$1 $2").trim();
        if (spaced.isEmpty()) {
            return key;
        }
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }

    // Prettify machine values for display only: 24-hour time -> 12-hour, ISO date -> readable; others untouched.
    private String displayText(Object value) {
        if (value == null) {
            return "";
        }
        String s = String.valueOf(value).trim();
        String time = formatTime(s);
        if (time != null) {
            return time;
        }
        String date = formatDate(s);
        return date != null ? date : s;
    }

    private String formatTime(String s) {
        if (!s.matches("\\d{1,2}:\\d{2}(:\\d{2})?")) {
            return null;
        }
        String[] parts = s.split(":");
        try {
            return LocalTime.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]))
                    .format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH));
        } catch (Exception e) {
            return null;
        }
    }

    private String formatDate(String s) {
        if (!s.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return null;
        }
        try {
            return LocalDate.parse(s).format(DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH));
        } catch (Exception e) {
            return null;
        }
    }
}
