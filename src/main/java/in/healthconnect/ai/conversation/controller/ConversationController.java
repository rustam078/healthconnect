package in.healthconnect.ai.conversation.controller;

import in.healthconnect.ai.conversation.dto.ConversationSummary;
import in.healthconnect.ai.conversation.dto.MessageView;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// Read APIs for the chat session list and one chat's history (USER + ASSISTANT only). Used by the test
// chat UI to show past sessions and reopen them.
@RestController
@RequestMapping("/api/v1/assistant/conversations")
public class ConversationController {

    private final ConversationStore store;

    public ConversationController(ConversationStore store) {
        this.store = store;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<ConversationSummary>>> list() {
        List<ConversationSummary> out = store.list().stream().map(this::toSummary).toList();
        return ResponseEntity.ok(ApiResponse.success(out, "ok"));
    }

    @GetMapping("/{sessionId}/messages")
    public ResponseEntity<ApiResponse<List<MessageView>>> messages(@PathVariable String sessionId) {
        List<MessageView> out = store.displayMessages(sessionId).stream().map(this::toView).toList();
        return ResponseEntity.ok(ApiResponse.success(out, "ok"));
    }

    private ConversationSummary toSummary(AiConversation c) {
        return new ConversationSummary(c.getId(), c.getSessionId(), c.getName(), c.getStatus(), c.getUpdatedAt());
    }

    private MessageView toView(AiConversationMessage m) {
        return new MessageView(m.getRole().name(), m.getContent(),
                m.getPromptTokens(), m.getCompletionTokens(), m.getTotalTokens(), m.getCreatedAt());
    }
}
