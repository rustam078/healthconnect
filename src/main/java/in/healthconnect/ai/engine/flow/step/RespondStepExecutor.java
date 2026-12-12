package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.support.Placeholders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Executes {@link StepType#RESPOND} steps: renders the configured final response
 * with slot placeholders and marks the flow completed.
 */
@Component
public class RespondStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(RespondStepExecutor.class);

    @Override
    public StepType supportedType() {
        return StepType.RESPOND;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        String template = (step.message() != null && !step.message().isBlank())
                ? step.message()
                : "Your request is complete.";
        String rendered = Placeholders.fill(template, context.getCollectedSlots());
        log.info("[STEP:RESPOND] step={} flow COMPLETED", step.id());
        return StepExecutionResult.completed(rendered);
    }
}
