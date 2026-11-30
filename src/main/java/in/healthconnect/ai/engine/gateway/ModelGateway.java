package in.healthconnect.ai.engine.gateway;
import in.healthconnect.ai.engine.config.AiModelRepository;
import in.healthconnect.ai.engine.config.AiModel;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Service;

// Turns the enabled ai_model row (key/base-url/model from the DB) into a usable ChatClient, and
// caches it until that config changes. One place that connects DB config to the LLM.
@Service
public class ModelGateway {

    private final AiModelRepository modelRepository;

    private volatile ChatClient cachedClient;
    private volatile String cachedSignature;

    public ModelGateway(AiModelRepository modelRepository) {
        this.modelRepository = modelRepository;
    }

    // The ChatClient for the currently enabled model, or null if none is configured.
    public ChatClient chatClient() {
        AiModel model = modelRepository.findFirstByEnabledTrueAndDeletedFalseOrderByIdAsc().orElse(null);
        if (model == null) {
            return null;
        }
        String signature = model.getBaseUrl() + "|" + model.getModelName() + "|" + model.getApiKey();
        if (!signature.equals(cachedSignature)) {
            cachedClient = build(model);
            cachedSignature = signature;
        }
        return cachedClient;
    }

    // Programmatic construction - the OpenAI-compatible endpoint + key + model all come from the DB.
    private ChatClient build(AiModel model) {
        OpenAiChatModel chatModel = OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                        .baseUrl(model.getBaseUrl())
                        .apiKey(model.getApiKey())
                        .model(model.getModelName())
                        .build())
                .build();
        return ChatClient.builder(chatModel).build();
    }
}
