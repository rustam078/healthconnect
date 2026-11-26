package in.healthconnect.ai.intent;

import in.healthconnect.ai.model.AssistantChatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

// Phase 2 step-2: send a detected intent to its own branch. Each specific intent returns a
// placeholder for now (real flows come later); anything else - GENERAL, or a new DB intent that has
// no code branch yet - safely falls through to plain LLM chat. Routing on the intent name (String).
@Service
public class IntentRouter {

    private static final Logger log = LoggerFactory.getLogger(IntentRouter.class);

    private final AssistantChatService chat;

    public IntentRouter(AssistantChatService chat) {
        this.chat = chat;
    }

    // Pick the branch for this intent name and return its reply.
    public String route(String intentName, String question) {
        log.info("[FLOW·ai][route] intent={} -> branch", intentName);
        return switch (intentName) {
            case "BOOK_APPOINTMENT" -> "Appointment booking is coming soon.";
            case "MY_APPOINTMENTS" -> "Viewing your appointments is coming soon.";
            case "MY_REPORTS" -> "Viewing your reports is coming soon.";
            default -> chat.ask(question);   // GENERAL or any intent without a branch yet
        };
    }
}
