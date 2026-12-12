package in.healthconnect.ai.conversation.service;
import in.healthconnect.ai.conversation.entity.MessageRole;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.repository.AiConversationMessageRepository;
import in.healthconnect.ai.conversation.repository.AiConversationRepository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

// Reads/writes the conversation transcript. The engine opens (or resumes) a session, appends each turn,
// and can read the history back. Token counts ride along on assistant turns for cost measurement.
@Service
@RequiredArgsConstructor
public class ConversationStore {

    private final AiConversationRepository conversations;
    private final AiConversationMessageRepository messages;

    // Resume this user's session, or start a fresh ACTIVE one. A sessionId that belongs to someone else is
    // never reused (no hijacking) - we start a new session instead.
    public AiConversation openOrStart(String sessionId, String userRef) {
        if (sessionId != null && !sessionId.isBlank()) {
            AiConversation existing = conversations.findBySessionId(sessionId).orElse(null);
            if (existing != null && Objects.equals(existing.getUserRef(), userRef)) {
                return existing;
            }
            if (existing == null) {
                return create(sessionId, userRef);
            }
        }
        return create(UUID.randomUUID().toString(), userRef);
    }

    public AiConversationMessage addUser(Integer conversationId, String content) {
        return messages.save(base(conversationId, MessageRole.USER, content).build());
    }

    public AiConversationMessage addTool(Integer conversationId, String toolName, String content) {
        return messages.save(base(conversationId, MessageRole.TOOL, content).toolName(toolName).build());
    }

    public AiConversationMessage addAssistant(Integer conversationId, String content, TokenUsage usage) {
        return messages.save(base(conversationId, MessageRole.ASSISTANT, content)
                .promptTokens(usage.prompt()).completionTokens(usage.completion()).totalTokens(usage.total())
                .build());
    }

    public List<AiConversationMessage> history(Integer conversationId) {
        return messages.findByConversationIdOrderByIdAsc(conversationId);
    }

    // The last `limit` turns, oldest first - the context window we feed the LLM each turn.
    public List<AiConversationMessage> recentHistory(Integer conversationId, int limit) {
        List<AiConversationMessage> recent = new ArrayList<>(
                messages.findByConversationIdAndRoleInOrderByIdDesc(conversationId,
                        List.of(MessageRole.USER, MessageRole.ASSISTANT),
                        PageRequest.of(0, limit)));

        Collections.reverse(recent);
        return recent;
    }

    // Name a conversation from its first user message (only if it has no name yet).
    public void nameIfAbsent(Integer conversationId, String firstMessage) {
        conversations.findById(conversationId).ifPresent(c -> {
            if (c.getName() == null || c.getName().isBlank()) {
                c.setName(shortLabel(firstMessage));
                conversations.save(c);
            }
        });
    }

    // This user's conversations, most recently used first - the session list.
    public List<AiConversation> list(String userRef) {
        return conversations.findByUserRefOrderByUpdatedAtDesc(userRef);
    }

    // Read-only ownership-checked lookup for an existing conversation session.
    public java.util.Optional<AiConversation> findOwned(String sessionId, String userRef) {
        if (sessionId == null || sessionId.isBlank()) {
            return java.util.Optional.empty();
        }
        return conversations.findBySessionId(sessionId)
                .filter(c -> Objects.equals(c.getUserRef(), userRef));
    }

    // The chat to show for a session: USER + ASSISTANT turns only (TOOL rows are internal). Only the
    // conversation's owner may read it - another user gets 403.
    public List<AiConversationMessage> displayMessages(String sessionId, String userRef) {
        AiConversation c = conversations.findBySessionId(sessionId).orElse(null);
        if (c == null) {
            return List.of();
        }
        if (!Objects.equals(c.getUserRef(), userRef)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your conversation");
        }
        return messages.findByConversationIdAndRoleInOrderByIdAsc(c.getId(), List.of(MessageRole.USER, MessageRole.ASSISTANT));
    }

    private String shortLabel(String text) {
        if (text == null) {
            return null;
        }
        String t = text.strip();
        return t.length() <= 30 ? t : t.substring(0, 30) + "…";
    }

    // Mark a conversation ACTIVE/COMPLETED/FAILED and (optionally) record the detected intent.
    public void setStatus(Integer conversationId, String status, String intent) {
        conversations.findById(conversationId).ifPresent(c -> {
            c.setStatus(status);
            if (intent != null) {
                c.setIntent(intent);
            }
            conversations.save(c);
        });
    }

    private AiConversation create(String sessionId, String userRef) {
        return conversations.save(AiConversation.builder().sessionId(sessionId).userRef(userRef).status("ACTIVE").build());
    }

    private AiConversationMessage.AiConversationMessageBuilder base(Integer conversationId, MessageRole role,
                                                                    String content) {
        return AiConversationMessage.builder().conversationId(conversationId).role(role).content(content);
    }
}
