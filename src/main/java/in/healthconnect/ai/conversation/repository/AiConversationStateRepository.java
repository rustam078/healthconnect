package in.healthconnect.ai.conversation.repository;

import in.healthconnect.ai.conversation.entity.AiConversationState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AiConversationStateRepository extends JpaRepository<AiConversationState, Integer> {

    Optional<AiConversationState> findByConversationId(Integer conversationId);
}
