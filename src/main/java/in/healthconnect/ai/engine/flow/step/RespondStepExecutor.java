package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.DetailRenderer;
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
 * Executes {@link StepType#RESPOND} steps and marks the flow completed. Two modes:
 * - plain: {@code {{slot}}} placeholders filled from collected slots (final message).
 * - detail: when {@code fromStep} is set, render that step's output OBJECT - {@code {field}} in the
 *   message from the object, plus each configured {@link ListSection} (e.g. medicines, tests).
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
        String rendered = (step.fromStep() != null && !step.fromStep().isBlank())
                ? renderFromStepOutput(context, step)
                : Placeholders.fill(plainTemplate(step), context.getCollectedSlots());
        log.info("[STEP:RESPOND] step={} flow COMPLETED", step.id());
        return StepExecutionResult.completed(rendered);
    }

    private String plainTemplate(FlowStep step) {
        return (step.message() != null && !step.message().isBlank()) ? step.message() : "Your request is complete.";
    }

    // Prior step ka output object render (shared DetailRenderer); object na mile to emptyMessage.
    private String renderFromStepOutput(FlowExecutionContext context, FlowStep step) {
        String rendered = DetailRenderer.render(
                context.getStepOutputs().get(step.fromStep()), step.message(), step.sections());
        if (rendered != null) {
            return rendered;
        }
        return (step.emptyMessage() != null && !step.emptyMessage().isBlank())
                ? step.emptyMessage() : "Us appointment ka koi record abhi nahi mila.";
    }
}
