package in.healthconnect.ai.conversation.entity;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// One assistant chat session. The client keeps the same sessionId for a whole conversation and starts a
// new one for a new chat. Messages (the turns) live in ai_conversation_message and point here by id.
@Entity
@Table(name = "ai_conversation")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiConversation extends BaseEntity {

    @Column(name = "session_id", nullable = false, unique = true, length = 64)
    private String sessionId;         // client-supplied conversation id (X-Ai-Session-Id)

    @Column(name = "name", length = 150)
    private String name;              // a short label (the first user message) so the chat is recognisable

    @Column(name = "user_ref", length = 100)
    private String userRef;           // who the chat is for (patient id / username); null for admin test

    @Column(name = "intent", length = 50)
    private String intent;            // detected intent, filled by the engine (null until known)

    @Column(name = "status", nullable = false, length = 20)
    private String status;            // ACTIVE / COMPLETED / FAILED
}
