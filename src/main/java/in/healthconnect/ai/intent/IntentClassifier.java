package in.healthconnect.ai.intent;

import in.healthconnect.ai.model.ModelGateway;
import in.healthconnect.ai.prompt.AiPrompts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

// Phase 2 step-1: ask the LLM which Intent a user's message belongs to - and ONLY that.
// No booking/reading happens yet; this just proves the model understands the request.
// Every step logs with the [FLOW·ai][intent] tag so a wrong answer is easy to trace.
@Service
public class IntentClassifier {

    private static final Logger log = LoggerFactory.getLogger(IntentClassifier.class);

    private final ModelGateway modelGateway;

    public IntentClassifier(ModelGateway modelGateway) {
        this.modelGateway = modelGateway;
    }

    // Detect the Intent of a question. Falls back to GENERAL if no model or an unclear reply.
    public IntentResult classify(String question) {
        log.info("[FLOW·ai][intent] input question=\"{}\"", question);
        ChatClient client = modelGateway.chatClient();
        if (client == null) {
            log.info("[FLOW·ai][intent] no model enabled -> GENERAL");
            return new IntentResult(Intent.GENERAL, "no-model");
        }
        String raw = askModel(client, question);
        Intent intent = match(raw);
        log.info("[FLOW·ai][intent] raw=\"{}\" -> intent={}", raw, intent);
        return new IntentResult(intent, raw);
    }

    // One LLM call: the classifier rules (system) + the user's message. Reply = a single key.
    private String askModel(ChatClient client, String question) {
        try {
            String reply = client.prompt().system(systemPrompt()).user(question).call().content();
            return reply == null ? "" : reply;
        } catch (Exception e) {
            log.warn("[FLOW·ai][intent] model call failed: {}", e.getMessage());
            return "";
        }
    }

    // Find which Intent key appears in the model's reply; default GENERAL if none match.
    private Intent match(String raw) {
        String text = raw.toUpperCase();
        for (Intent intent : Intent.values()) {
            if (text.contains(intent.name())) {
                return intent;
            }
        }
        return Intent.GENERAL;
    }

    // Take the central prompt and fill {intentKeys} with the live list from the Intent enum.
    private String systemPrompt() {
        return AiPrompts.INTENT_CLASSIFY.replace("{intentKeys}", intentKeys());
    }

    // Build the "- KEY: meaning" lines from the enum - the enum stays the source of truth.
    private String intentKeys() {
        StringBuilder keys = new StringBuilder();
        for (Intent intent : Intent.values()) {
            keys.append("- ").append(intent.name()).append(": ").append(intent.description()).append("\n");
        }
        return keys.toString();
    }
}
