package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.intent.flow.value.DataReference;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.tool.dto.ToolResult;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Executes {@link StepType#TOOL} steps via {@link ToolExecutionPort}.
 * Resolves inputs from slots/step outputs/constants and enforces explicit confirmation
 * whenever {@code requiresConfirmation == true}.
 */
@Component
@RequiredArgsConstructor
public class ToolStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolStepExecutor.class);
    private final ToolExecutionPort toolExecutionPort;

    @Override
    public StepType supportedType() {
        return StepType.TOOL;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        String toolName = step.tool();
        if (toolName == null || toolName.isBlank()) {
            return StepExecutionResult.failed("Flow configuration error.", "TOOL step missing tool name: " + step.id());
        }

        Map<String, Object> resolvedInputs = new LinkedHashMap<>();
        if (step.inputs() != null) {
            for (Map.Entry<String, DataReference> entry : step.inputs().entrySet()) {
                Object value = context.resolveDataReference(entry.getValue());
                if (value == null || (value instanceof String s && s.isBlank())) {
                    return StepExecutionResult.failed(
                            "Required information is missing to run this step.",
                            "Missing input '" + entry.getKey() + "' for tool '" + toolName + "'"
                    );
                }
                resolvedInputs.put(entry.getKey(), value);
            }
        }

        boolean requiresConfirmation = Boolean.TRUE.equals(step.requiresConfirmation());
        if (requiresConfirmation && !context.isConfirmationGrantedForTurn()) {
            return StepExecutionResult.failed(
                    "Explicit confirmation is required before completing this action.",
                    "Confirmation required for tool: " + toolName
            );
        }

        boolean confirmed = requiresConfirmation && context.isConfirmationGrantedForTurn();
        context.setConfirmationGrantedForTurn(false);

        log.info("[STEP:TOOL] step={} invoking tool={} confirmed={} inputKeys={}",
                step.id(), toolName, confirmed, resolvedInputs.keySet());
        ToolResult result = toolExecutionPort.execute(toolName, resolvedInputs, confirmed);
        context.recordToolExecution(toolName, result.ok(), result.message());
        log.info("[STEP:TOOL] step={} tool={} ok={} msg={}", step.id(), toolName, result.ok(), result.message());

        if (!result.ok()) {
            return StepExecutionResult.failed(
                    "I could not complete that request right now. Please try again or review your selections.",
                    "Tool '" + toolName + "' failed: " + result.message()
            );
        }

        if (result.output() != null) {
            context.getStepOutputs().put(step.id(), result.output());
        }
        return StepExecutionResult.nextStep();
    }
}
