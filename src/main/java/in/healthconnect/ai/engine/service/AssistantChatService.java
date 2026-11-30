package in.healthconnect.ai.engine.service;
import in.healthconnect.ai.engine.gateway.ModelGateway;

import in.healthconnect.ai.engine.prompt.AiPrompts;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

// Phase 1: the first real LLM call. The model (key/base-url/model id) comes from the DB via
// ModelGateway - no tools/memory yet. If no model is enabled, we answer gracefully.
@Service
public class AssistantChatService {

    private final ModelGateway modelGateway;

    public AssistantChatService(ModelGateway modelGateway) {
        this.modelGateway = modelGateway;
    }

    // Send the question to the enabled LLM and return its text reply.
    public String ask(String question) {
        ChatClient client = modelGateway.chatClient();
        if (client == null) {
            return "No AI model is enabled. Add an enabled row to the ai_model table (name, base_url, model_name, api_key).";
        }
        try {
            return client.prompt().system(AiPrompts.GENERAL_CHAT).user(question).call().content();
        } catch (Exception e) {
            // Bad key, unreachable endpoint, wrong model - don't crash, explain.
            return "AI model call failed (" + e.getMessage() + "). Check the ai_model row.";
        }
    }
}
