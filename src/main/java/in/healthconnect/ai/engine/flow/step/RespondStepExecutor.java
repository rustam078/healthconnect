package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.TemplateRenderer;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.ListSection;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.support.Placeholders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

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

    // Prior step ka output object render: message me {field} us object se, phir har list section per-item.
    private String renderFromStepOutput(FlowExecutionContext context, FlowStep step) {
        Object raw = context.getStepOutputs().get(step.fromStep());
        if (!(raw instanceof Map<?, ?> object)) {
            return (step.emptyMessage() != null && !step.emptyMessage().isBlank())
                    ? step.emptyMessage() : "Us appointment ka koi record abhi nahi mila.";
        }
        StringBuilder sb = new StringBuilder();
        if (step.message() != null && !step.message().isBlank()) {
            sb.append(TemplateRenderer.render(step.message(), object));
        }
        if (step.sections() != null) {
            for (ListSection section : step.sections()) {
                appendSection(sb, section, object.get(section.field()));
            }
        }
        return sb.toString().strip();
    }

    private void appendSection(StringBuilder sb, ListSection section, Object listValue) {
        if (section == null) {
            return;
        }
        sb.append("\n\n");
        if (section.header() != null && !section.header().isBlank()) {
            sb.append(section.header());
        }
        List<?> items = (listValue instanceof List<?> list) ? list : List.of();
        if (items.isEmpty()) {
            if (section.emptyText() != null && !section.emptyText().isBlank()) {
                sb.append("\n").append(section.emptyText());
            }
            return;
        }
        for (Object item : items) {
            if (item instanceof Map<?, ?> row && section.template() != null) {
                sb.append("\n").append(TemplateRenderer.render(section.template(), row));
            }
        }
    }
}
