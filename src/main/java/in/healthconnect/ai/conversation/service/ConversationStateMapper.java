package in.healthconnect.ai.conversation.service;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.entity.AiConversationState;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// AiConversationState (JPA entity) -> ConversationStateView (typed snapshot). JSON columns jsonCodec se
// parse hote. Mapping ko service se alag rakha taaki service sirf state transitions handle kare.
@Component
@RequiredArgsConstructor
public class ConversationStateMapper {

    private final ConversationStateJsonCodec jsonCodec;

    public ConversationStateView toView(AiConversationState state) {
        return ConversationStateView.builder()
                .id(state.getId())
                .conversationId(state.getConversationId())
                .activeIntent(state.getActiveIntent())
                .flowId(state.getFlowId())
                .currentStepId(state.getCurrentStepId())
                .collectedSlots(jsonCodec.readMap(state.getCollectedSlotsJson()))
                .stepOutputs(jsonCodec.readMap(state.getStepOutputsJson()))
                .availableOptions(jsonCodec.readOptionList(state.getAvailableOptionsJson()))
                .selectedOption(jsonCodec.readOption(state.getSelectedOptionJson()))
                .pendingSuggestion(jsonCodec.readOption(state.getPendingSuggestionJson()))
                .confirmationPending(state.isConfirmationPending())
                .pendingConfirmation(jsonCodec.readMap(state.getPendingConfirmationJson()))
                .status(state.getStatus())
                .createdAt(state.getCreatedAt())
                .updatedAt(state.getUpdatedAt())
                .hints(jsonCodec.readMap(state.getHintsJson()))
                .build();
    }
}
