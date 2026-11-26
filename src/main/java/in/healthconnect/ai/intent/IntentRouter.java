package in.healthconnect.ai.intent;

import in.healthconnect.ai.model.AssistantChatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// Phase 2 step-2: send a detected intent to its own branch. For now each specific intent returns a
// placeholder (real flows come later); GENERAL falls back to plain LLM chat. This proves routing works.
@Service
public class IntentRouter {

    private static final Logger log = LoggerFactory.getLogger(IntentRouter.class);

    private final AssistantChatService chat;

    public IntentRouter(AssistantChatService chat) {
        this.chat = chat;
    }

    // Pick the branch for this intent and return its reply.
    public String route(Intent intent, String question) {
        log.info("[FLOW·ai][route] intent={} -> branch", intent);
        return switch (intent) {
            case BOOK_APPOINTMENT -> "Appointment booking is coming soon.";
            case MY_APPOINTMENTS -> "Viewing your appointments is coming soon.";
            case MY_REPORTS -> "Viewing your reports is coming soon.";
            case GENERAL -> chat.ask(question);
        };
    }
}
