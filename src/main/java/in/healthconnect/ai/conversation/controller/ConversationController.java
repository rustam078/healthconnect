package in.healthconnect.ai.conversation.controller;

import in.healthconnect.ai.conversation.dto.ConversationStateView;
import in.healthconnect.ai.conversation.dto.ConversationSummary;
import in.healthconnect.ai.conversation.dto.MessageView;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.service.AiConversationStateService;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.portal.CurrentUserProvider;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// Read APIs for the chat session list, one chat's history (USER + ASSISTANT only), and saved flow state.
// Everything is scoped to the logged-in user, so each user only ever sees their own chats.
@RestController
@RequestMapping("/api/v1/assistant/conversations")
public class ConversationController {

    private final ConversationStore store;
    private final AiConversationStateService stateService;
    private final CurrentUserProvider currentUser;

    public ConversationController(ConversationStore store, CurrentUserProvider currentUser) {
        this(store, null, currentUser);
    }

    @Autowired
    public ConversationController(
            ConversationStore store,
            AiConversationStateService stateService,
            CurrentUserProvider currentUser
    ) {
        this.store = store;
        this.stateService = stateService;
        this.currentUser = currentUser;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<ConversationSummary>>> list() {
        List<ConversationSummary> out = store.list(currentUserRef()).stream().map(this::toSummary).toList();
        return ResponseEntity.ok(ApiResponse.success(out, "ok"));
    }

    @GetMapping("/{sessionId}/messages")
    public ResponseEntity<ApiResponse<List<MessageView>>> messages(@PathVariable String sessionId) {
        List<MessageView> out = store.displayMessages(sessionId, currentUserRef()).stream()
                .map(this::toView).toList();
        return ResponseEntity.ok(ApiResponse.success(out, "ok"));
    }

    @GetMapping("/{sessionId}/state")
    public ResponseEntity<ApiResponse<ConversationStateView>> state(@PathVariable String sessionId) {
        if (stateService == null) {
            return ResponseEntity.ok(ApiResponse.success(null, "ok"));
        }
        String userRef = currentUserRef();
        AiConversation conv = store.findOwned(sessionId, userRef)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation not found"));
        ConversationStateView view = stateService.findState(conv.getId(), userRef).orElse(null);
        return ResponseEntity.ok(ApiResponse.success(view, "ok"));
    }

    // The logged-in user's id (from the JWT), used to scope every read to that user.
    private String currentUserRef() {
        return String.valueOf(currentUser.currentUser().getId());
    }

    private ConversationSummary toSummary(AiConversation c) {
        return new ConversationSummary(c.getId(), c.getSessionId(), c.getName(), c.getStatus(), c.getUpdatedAt());
    }

    private MessageView toView(AiConversationMessage m) {
        return new MessageView(m.getRole().name(), m.getContent(),
                m.getPromptTokens(), m.getCompletionTokens(), m.getTotalTokens(), m.getCreatedAt());
    }
}
