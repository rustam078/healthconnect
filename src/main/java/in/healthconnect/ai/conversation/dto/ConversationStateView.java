package in.healthconnect.ai.conversation.dto;

import in.healthconnect.ai.conversation.entity.FlowExecutionStatus;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Typed snapshot of a conversation's persisted execution state.
 * Preserves JSON value types inside {@code collectedSlots}, {@code stepOutputs}, and {@code pendingConfirmation}.
 */
public record ConversationStateView(
        Integer id,
        Integer conversationId,
        String activeIntent,
        Integer flowId,
        Integer flowVersion,
        String currentStepId,
        Map<String, Object> collectedSlots,
        Map<String, Object> stepOutputs,
        List<OptionItem> availableOptions,
        OptionItem selectedOption,
        OptionItem pendingSuggestion,
        boolean confirmationPending,
        Map<String, Object> pendingConfirmation,
        FlowExecutionStatus status,
        Instant createdAt,
        Instant updatedAt,
        Map<String, Object> hints
) {
    public ConversationStateView(
            Integer id,
            Integer conversationId,
            String activeIntent,
            Integer flowId,
            Integer flowVersion,
            String currentStepId,
            Map<String, Object> collectedSlots,
            List<OptionItem> availableOptions,
            OptionItem selectedOption,
            OptionItem pendingSuggestion,
            boolean confirmationPending,
            Map<String, Object> pendingConfirmation,
            FlowExecutionStatus status,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(
                id,
                conversationId,
                activeIntent,
                flowId,
                flowVersion,
                currentStepId,
                collectedSlots,
                Map.of(),
                availableOptions,
                selectedOption,
                pendingSuggestion,
                confirmationPending,
                pendingConfirmation,
                status,
                createdAt,
                updatedAt,
                Map.of()
        );
    }
}
