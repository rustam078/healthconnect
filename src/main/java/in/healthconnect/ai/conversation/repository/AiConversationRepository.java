package in.healthconnect.ai.conversation.repository;
import in.healthconnect.ai.conversation.entity.AiConversation;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AiConversationRepository extends JpaRepository<AiConversation, Integer> {

    // Find the (single) conversation for a client session id.
    Optional<AiConversation> findBySessionId(String sessionId);

    // A user's conversations, most recently used first - the session list (scoped to the logged-in user).
    List<AiConversation> findByUserRefOrderByUpdatedAtDesc(String userRef);
}
