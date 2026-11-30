package in.healthconnect.ai.conversation.entity;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

// One turn in a conversation: a user message, an assistant reply, or a tool result. Append-only; ordered
// by id. Assistant turns also store the LLM token counts so we can measure how many tokens a chat used.
@Entity
@Table(name = "ai_conversation_message")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiConversationMessage extends BaseEntity {

    @Column(name = "conversation_id", nullable = false)
    private Integer conversationId;   // plain FK to ai_conversation (kept simple - no lazy proxy)

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 10)
    private MessageRole role;

    @Column(name = "content", columnDefinition = "TEXT")
    private String content;

    @Column(name = "tool_name", length = 100)
    private String toolName;          // set only for TOOL messages

    @Column(name = "prompt_tokens")
    private Integer promptTokens;

    @Column(name = "completion_tokens")
    private Integer completionTokens;

    @Column(name = "total_tokens")
    private Integer totalTokens;
}
