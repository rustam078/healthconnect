package in.healthconnect.ai.engine.service;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.MessageRole;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.gateway.ModelGateway;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

// The one generic LLM call used everywhere. The caller supplies only what varies (system prompt, recent
// history, the user message); the model/key/url (fixed for all) come from ModelGateway. Returns the reply
// plus the token usage read from the model response.
@Service
@RequiredArgsConstructor
public class LlmService {

    private static final Logger log = LoggerFactory.getLogger(LlmService.class);
    private final ModelGateway modelGateway;

    public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage) {
        return complete(systemPrompt, history, userMessage, null);
    }

    // maxOutputTokens: us ek call ke liye reply ki lambai cap karo (null = model ka default). General/
    // off-flow jawab chhote rakhne ke liye use hota hai; baaki config DB se aati hai.
    public LlmResponse complete(String systemPrompt, List<ChatTurn> history, String userMessage, Integer maxOutputTokens) {
        ChatClient client = modelGateway.chatClient();
        if (client == null) {
            log.warn("[llm] no enabled AI model configured");
            return LlmResponse.failed("AI assistant abhi available nahi hai. Admin se ek model enable karwayein.");
        }
        try {
            var request = client.prompt()
                    .system(systemPrompt)
                    .messages(toMessages(history))
                    .user(userMessage);
            if (maxOutputTokens != null) {
                // Options ModelGateway se banao taaki thinking-off/temperature saath rahein (warna reasoning on ho jaata).
                request = request.options(modelGateway.callOptions(maxOutputTokens));
            }
            ChatResponse response = request.call().chatResponse();
            String reply = response.getResult().getOutput().getText();
            return new LlmResponse(reply, usageOf(response));
        } catch (Exception e) {
            log.warn("[llm] call failed: {}", e.getMessage());
            return LlmResponse.failed("Assistant abhi thodi der ke liye busy hai — kripya ek minute me dobara bhejein.");
        }
    }

    // Map our neutral history turns to Spring AI messages (user vs assistant).
    private List<Message> toMessages(List<ChatTurn> history) {
        List<Message> out = new ArrayList<>();
        for (ChatTurn turn : history) {
            out.add(turn.role() == MessageRole.USER
                    ? new UserMessage(turn.content())
                    : new AssistantMessage(turn.content()));
        }
        return out;
    }

    // Pull input/output token counts out of the model response.
    private TokenUsage usageOf(ChatResponse response) {
        Usage usage = response.getMetadata().getUsage();
        return new TokenUsage(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
    }
}
