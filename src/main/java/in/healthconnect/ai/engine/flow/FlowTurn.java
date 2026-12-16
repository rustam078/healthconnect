package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.service.AiConversationStateService.ResumedConversationState;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.MessageInterpreter.InterpretationOutcome;
import lombok.Builder;

import java.util.List;

// Ek chat turn ke saare inputs ek bundle me — taaki engine ke helpers ko 6-7 alag params na dene pade.
@Builder
public record FlowTurn(
        AiConversation conversation,
        String userRef,
        String userMessage,
        ResumedConversationState resumed,
        List<ChatTurn> recentHistory,
        InterpretationOutcome outcome
) {
    public Integer conversationId() {
        return conversation == null ? null : conversation.getId();
    }

    public String sessionId() {
        return conversation == null ? null : conversation.getSessionId();
    }

    public InterpretationResult interp() {
        return outcome == null ? null : outcome.result();
    }
}
