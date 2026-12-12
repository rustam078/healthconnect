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

import java.util.LinkedHashMap;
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
        if (step.summary() != null) {
            for (String key : step.summary()) {
                Object value = context.getCollectedSlots().get(key);
                if (value != null) {
                    summaryMap.put(key, value);
                }
            }
        }

        String header = (step.message() != null && !step.message().isBlank())
                ? Placeholders.fill(step.message(), context.getCollectedSlots())
                : "Please confirm the details below before proceeding:";

        StringBuilder sb = new StringBuilder(header);
        summaryMap.forEach((k, v) -> sb.append("\n- **").append(k).append(":** ").append(v));
        sb.append("\n\nReply **yes** to confirm or **no** to decline.");

        context.setConfirmationPending(true);
        context.setPendingConfirmation(summaryMap);
        context.setConfirmationGrantedForTurn(false);
        log.info("[STEP:CONFIRM] step={} awaiting confirmation summaryKeys={}", step.id(), summaryMap.keySet());
        return StepExecutionResult.waitConfirmation(sb.toString());
    }
}
