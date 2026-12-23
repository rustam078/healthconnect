package in.healthconnect.ai.engine.gateway;
import in.healthconnect.ai.engine.config.AiModelRepository;
import in.healthconnect.ai.engine.config.AiModel;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.openai.OpenAiChatModel;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Service;

import java.util.Map;

// Turns the enabled ai_model row (key/base-url/model from the DB) into a usable ChatClient, and
// caches it until that config changes. One place that connects DB config to the LLM.
@Service
@RequiredArgsConstructor
public class ModelGateway {

    private final AiModelRepository modelRepository;

    private volatile ChatClient cachedClient;
    private volatile String cachedSignature;

    // The ChatClient for the currently enabled model, or null if none is configured.
    public ChatClient chatClient() {
        AiModel model = modelRepository.findFirstByEnabledTrueAndDeletedFalseOrderByIdAsc().orElse(null);
        if (model == null) {
            return null;
        }
        String signature = model.getBaseUrl() + "|" + model.getModelName() + "|" + model.getApiKey()
                + "|" + model.getTemperature() + "|" + model.getMaxTokens() + "|" + model.getReasoning();
        if (!signature.equals(cachedSignature)) {
            cachedClient = build(model);
            cachedSignature = signature;
        }
        return cachedClient;
    }

    // Per-call runtime options: maxTokens override PLUS the model's temperature & thinking-off flag. Zaruri -
    // warna sirf maxTokens set karne pe model ka enable_thinking=false drop ho jaata (reasoning wapas on,
    // output tokens blast). maxOutputTokens null = sirf thinking-off/temperature carry hoti.
    public OpenAiChatOptions.Builder callOptions(Integer maxOutputTokens) {
        AiModel model = modelRepository.findFirstByEnabledTrueAndDeletedFalseOrderByIdAsc().orElse(null);
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder();
        if (maxOutputTokens != null) {
            options.maxTokens(maxOutputTokens);
        }
        if (model != null && model.getTemperature() != null) {
            options.temperature(model.getTemperature());
        }
        if (model != null && Boolean.FALSE.equals(model.getReasoning())) {
            options.extraBody(Map.of("chat_template_kwargs", Map.of("enable_thinking", false)));
        }
        return options;
    }

    // Programmatic construction - endpoint/key/model from the DB; temperature/maxTokens applied only when set.
    private ChatClient build(AiModel model) {
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
                .baseUrl(model.getBaseUrl())
                .apiKey(model.getApiKey())
                .model(model.getModelName());
        if (model.getTemperature() != null) {
            options.temperature(model.getTemperature());
        }
        if (model.getMaxTokens() != null) {
            options.maxTokens(model.getMaxTokens());
        }
        // Thinking models (e.g. Nemotron) reason in output tokens; this asks them to skip it for lower latency.
        if (Boolean.FALSE.equals(model.getReasoning())) {
            options.extraBody(Map.of("chat_template_kwargs", Map.of("enable_thinking", false)));
        }
        OpenAiChatModel chatModel = OpenAiChatModel.builder().options(options.build()).build();
        // SimpleLoggerAdvisor: request/response + token usage DEBUG log (observability). Dekhne ke liye
        // application.properties me: logging.level.org.springframework.ai.chat.client.advisor=DEBUG
        return ChatClient.builder(chatModel)
                .defaultAdvisors(new SimpleLoggerAdvisor())
                .build();
    }
}
