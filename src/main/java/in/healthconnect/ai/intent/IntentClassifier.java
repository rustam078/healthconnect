package in.healthconnect.ai.intent;

import in.healthconnect.ai.observe.AiChatHistory;
import in.healthconnect.ai.model.ModelGateway;
import in.healthconnect.ai.prompt.AiPrompts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.List;

// Phase 2: ask the LLM which intent a user's message belongs to - and ONLY that. The list of intents
// now comes from the ai_intent table (DB), so new intents need no recompile. Returns an intent name
// (String). Falls back to GENERAL when there is no model or the reply is unclear.
@Service
public class IntentClassifier {

    private static final Logger log = LoggerFactory.getLogger(IntentClassifier.class);
    private static final String DEFAULT_INTENT = "GENERAL";

    private final ModelGateway modelGateway;
    private final AiIntentRepository intentRepository;
    private final AiChatHistory  chatHistory;

    public IntentClassifier(ModelGateway modelGateway, AiIntentRepository intentRepository,AiChatHistory chatHistory) {
        this.modelGateway = modelGateway;
        this.intentRepository = intentRepository;
        this.chatHistory = chatHistory;
    }

    // Detect the intent name of a question using the enabled intents from the DB.
    public IntentResult classify(String chatlog, String question) {
        log.info("[FLOW·ai][intent] input question=\"{}\"", question);
        List<AiIntent> enabledIntents = intentRepository.findByEnabledTrueOrderByIdAsc();
        ChatClient chatClient = modelGateway.chatClient();
        if (chatClient == null) {
            log.info("[FLOW·ai][intent] no model enabled -> {}", DEFAULT_INTENT);
            return new IntentResult(DEFAULT_INTENT, "no-model");
        }

        String rawReply = askModel(chatClient,chatlog, question, enabledIntents);


        String intentName = match(rawReply, enabledIntents);
        log.info("[FLOW·ai][intent] raw=\"{}\" -> intent={}", rawReply, intentName);
        return new IntentResult(intentName, rawReply);
    }

    // One LLM call: the classifier rules (system) + the user's message. Reply = a single key.
    private String askModel(ChatClient chatClient,String chatlog, String question, List<AiIntent> enabledIntents) {
        try {
            String reply = chatClient.prompt().system(systemPrompt(enabledIntents)).messages(chatHistory.toAiContext(chatlog, 10)).user(question).call().content();
            return reply == null ? "" : reply;
        } catch (Exception e) {
            log.warn("[FLOW·ai][intent] model call failed: {}", e.getMessage());
            return "";
        }
    }

    // Find which intent key appears in the model's reply; default GENERAL if none match.
    private String match(String rawReply, List<AiIntent> enabledIntents) {
        String replyUpper = rawReply.toUpperCase();
        for (AiIntent candidate : enabledIntents) {
            if (replyUpper.contains(candidate.getName().toUpperCase())) {
                return candidate.getName();
            }
        }
        return DEFAULT_INTENT;
    }

    // Take the central prompt and fill {intentKeys} with the live list from the DB.
    private String systemPrompt(List<AiIntent> enabledIntents) {
        return AiPrompts.INTENT_CLASSIFY.replace("{intentKeys}", intentKeyLines(enabledIntents));
    }

    // Build the "- KEY: meaning" lines from the enabled intents - the DB is the source of truth.
    private String intentKeyLines(List<AiIntent> enabledIntents) {
        StringBuilder keyLines = new StringBuilder();
        for (AiIntent intent : enabledIntents) {
            keyLines.append("- ").append(intent.getName()).append(": ").append(intent.getDescription()).append("\n");
        }
        return keyLines.toString();
    }
}
