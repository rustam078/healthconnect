package in.healthconnect.ai.conversation.repository;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.entity.MessageRole;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface AiConversationMessageRepository extends JpaRepository<AiConversationMessage, Integer> {

    // All turns of a conversation, oldest first.
    List<AiConversationMessage> findByConversationIdOrderByIdAsc(Integer conversationId);

    // The most recent turns (newest first); used with a page limit to get the last N for LLM context.
    List<AiConversationMessage> findByConversationIdOrderByIdDesc(Integer conversationId, Pageable pageable);

    // Only the given roles, oldest first - used to show the chat (USER + ASSISTANT, no TOOL rows).
    List<AiConversationMessage> findByConversationIdAndRoleInOrderByIdAsc(Integer conversationId,
                                                                         Collection<MessageRole> roles);
    List<AiConversationMessage> findByConversationIdAndRoleInOrderByIdDesc(Integer conversationId, Collection<MessageRole> roles, Pageable pageable);
}
