package in.healthconnect.ai.engine.dto;

import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;

import java.util.List;

/**
 * Sanitized flow-engine execution diagnostics returned alongside {@link AgentReply}
 * for the admin/test chat UI.
 */
public record FlowExecutionView(
        String intent,
        String currentStepId,
        FlowExecutionStatus status,
        boolean waitingForInput,
        boolean waitingForConfirmation,
        boolean completed,
        List<ToolExecutionSummary> toolExecutions,
        String error
) {
    public record ToolExecutionSummary(String toolName, boolean ok, String message) {
    }
}
