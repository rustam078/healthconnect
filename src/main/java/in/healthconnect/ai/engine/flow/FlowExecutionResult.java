package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.engine.dto.FlowExecutionView;
import in.healthconnect.ai.engine.dto.FlowExecutionView.ToolExecutionSummary;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import lombok.Builder;

import java.util.List;

/**
 * Structured result returned by {@link FlowExecutionEngine}. Builder se banao - 13 fields positional
 * nahi (3 adjacent booleans transpose ho jaate the); sirf non-default fields set karo.
 */
@Builder
public record FlowExecutionResult(
        String sessionId,
        String reply,
        String intent,
        String currentStepId,
        FlowExecutionStatus status,
        boolean waitingForInput,
        boolean waitingForConfirmation,
        boolean completed,
        List<OptionItem> availableOptions,
        OptionItem pendingSuggestion,
        List<ToolExecutionSummary> toolExecutions,
        TokenUsage tokenUsage,
        String error
) {
    public FlowExecutionView toView() {
        return new FlowExecutionView(
                intent,
                currentStepId,
                status,
                waitingForInput,
                waitingForConfirmation,
                completed,
                toolExecutions == null ? List.of() : List.copyOf(toolExecutions),
                error
        );
    }
}
