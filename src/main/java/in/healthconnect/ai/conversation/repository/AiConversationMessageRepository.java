package in.healthconnect.ai.conversation.repository;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AiConversationMessageRepository extends JpaRepository<AiConversationMessage, Integer> {

    // All turns of a conversation, oldest first.
    List<AiConversationMessage> findByConversationIdOrderByIdAsc(Integer conversationId);
}
