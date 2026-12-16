package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.prompt.ResponseLimits;
import in.healthconnect.ai.engine.service.LlmService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// Off-flow turns (koi booking/flow active nahi) ke liye ek hi LLM call: ya to ek real intent start karne
// ka signal, ya seedha general chat reply. Isse interpreter + answer wale do call ek me ho jaate hain.
// GENERAL (catch-all) ko intent choice me nahi rakha jaata - wo hamesha chat reply path se jaata hai.
@Service
@RequiredArgsConstructor
public class OffFlowRouter {

    private static final Logger log = LoggerFactory.getLogger(OffFlowRouter.class);
    private static final String CATCH_ALL_INTENT = "GENERAL";
    private static final String FALLBACK_REPLY =
            "How can I help you today? I can assist with hospital questions or booking an appointment.";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final LlmService llmService;
    private final ObjectMapper objectMapper;

    // intent != null => us intent ka flow start karo; warna reply seedha user ko dikhao.
    public record OffFlowDecision(String intent, Map<String, Object> extractedSlots, String reply, TokenUsage usage) {
        public OffFlowDecision {
            extractedSlots = extractedSlots == null ? Map.of() : Map.copyOf(extractedSlots);
        }

        public boolean isChat() {
            return intent == null || intent.isBlank();
        }
    }

    public OffFlowDecision route(InterpreterContext context, List<ChatTurn> history, String userMessage) {
        String prompt = AiPrompts.OFFFLOW_ROUTER.replace("{intents}", formatIntents(context));
        LlmResponse response = llmService.complete(prompt, history, userMessage, ResponseLimits.GENERAL_ANSWER_TOKENS);
        TokenUsage usage = (response != null && response.usage() != null) ? response.usage() : TokenUsage.none();
        if (response == null || response.reply() == null || response.reply().isBlank()) {
            return chat(FALLBACK_REPLY, usage);
        }
        OffFlowDecision decision = parse(response.reply(), usage);
        // Hallucinated intent se bachao: sirf allowed real intent hi start ho.
        if (!decision.isChat() && !realIntentNames(context).contains(decision.intent())) {
            return chat(FALLBACK_REPLY, usage);
        }
        log.info("[OFFFLOW] decision intent={} chat={} tokens={}", decision.intent(), decision.isChat(), usage.total());
        return decision;
    }

    private OffFlowDecision parse(String rawReply, TokenUsage usage) {
        try {
            JsonNode root = objectMapper.readTree(stripFences(rawReply));
            if (root == null || !root.isObject()) {
                return chat(rawReply.trim(), usage);
            }
            String intent = text(root.get("intent"));
            if (intent != null && !intent.isBlank()) {
                JsonNode slotsNode = root.get("extractedSlots");
                Map<String, Object> slots = (slotsNode != null && slotsNode.isObject())
                        ? objectMapper.convertValue(slotsNode, MAP_TYPE) : Map.of();
                return new OffFlowDecision(intent.trim(), slots, null, usage);
            }
            String reply = text(root.get("reply"));
            return chat((reply == null || reply.isBlank()) ? FALLBACK_REPLY : reply, usage);
        } catch (Exception e) {
            log.warn("[OFFFLOW] parse failed, using raw reply: {}", e.getMessage());
            return chat(rawReply.trim(), usage);
        }
    }

    private OffFlowDecision chat(String reply, TokenUsage usage) {
        return new OffFlowDecision(null, Map.of(), reply, usage);
    }

    private List<String> realIntentNames(InterpreterContext context) {
        return context.allowedIntents().stream()
                .map(IntentInfo::name)
                .filter(name -> !CATCH_ALL_INTENT.equalsIgnoreCase(name))
                .toList();
    }

    private String formatIntents(InterpreterContext context) {
        String intents = context.allowedIntents().stream()
                .filter(intent -> !CATCH_ALL_INTENT.equalsIgnoreCase(intent.name()))
                .map(intent -> "- " + intent.name() + ": " + intent.description()
                        + " | COLLECT: " + collectSlotNames(context, intent.name()))
                .collect(Collectors.joining("\n"));
        return intents.isBlank() ? "(none)" : intents;
    }

    private String collectSlotNames(InterpreterContext context, String intentName) {
        List<SlotDefinition> slots = context.intentExtractableSlots().get(intentName);
        if (slots == null || slots.isEmpty()) {
            return "(none)";
        }
        return slots.stream().map(SlotDefinition::name).collect(Collectors.joining(", "));
    }

    private String text(JsonNode node) {
        return (node == null || node.isNull() || !node.isString()) ? null : node.asString();
    }

    private String stripFences(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline > 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }
}
