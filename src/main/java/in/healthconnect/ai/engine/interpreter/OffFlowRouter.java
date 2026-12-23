package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.prompt.ResponseLimits;
import in.healthconnect.ai.support.LlmJson;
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
    // mentions = HINT slot values (specialty/doctor/time) jo user ne start pe bola - hints ban jaate hain.
    public record OffFlowDecision(
            String intent, Map<String, Object> extractedSlots, Map<String, Object> mentions,
            String reply, TokenUsage usage) {
        public OffFlowDecision {
            extractedSlots = extractedSlots == null ? Map.of() : Map.copyOf(extractedSlots);
            mentions = mentions == null ? Map.of() : Map.copyOf(mentions);
        }

        public boolean isChat() {
            return intent == null || intent.isBlank();
        }
    }

    public OffFlowDecision route(InterpreterContext context, List<ChatTurn> history, String userMessage) {
        String prompt = AiPrompts.OFFFLOW_ROUTER.replace("{intents}", formatIntents(context));
        LlmResponse response = llmService.complete(prompt, history, userMessage, ResponseLimits.GENERAL_ANSWER_TOKENS);
        TokenUsage usage = (response != null && response.usage() != null) ? response.usage() : TokenUsage.none();
        // LLM fail (503/unavailable) -> uska clean message seedha dikhao, error-text parse mat karo.
        if (response != null && !response.ok()) {
            return chat(response.reply(), usage);
        }
        if (response == null || response.reply() == null || response.reply().isBlank()) {
            return chat(FALLBACK_REPLY, usage);
        }
        OffFlowDecision decision = parse(response.reply(), usage);
        // Hallucinated intent se bachao: sirf allowed real intent hi start ho. Match case-insensitive +
        // canonical naam use karo (model se case drift ho to bhi valid intent drop na ho / lookup chale).
        if (!decision.isChat()) {
            String raw = decision.intent();
            String canonical = realIntentNames(context).stream()
                    .filter(name -> name.equalsIgnoreCase(raw))
                    .findFirst().orElse(null);
            if (canonical == null) {
                return chat(FALLBACK_REPLY, usage);
            }
            decision = new OffFlowDecision(canonical, decision.extractedSlots(), decision.mentions(),
                    decision.reply(), decision.usage());
        }
        log.info("[OFFFLOW] decision intent={} chat={} tokens={}", decision.intent(), decision.isChat(), usage.total());
        return decision;
    }

    private OffFlowDecision parse(String rawReply, TokenUsage usage) {
        try {
            // LLM kabhi JSON ko fence/prose ke saath wrap karta -> sirf {...} nikaal ke parse karo.
            JsonNode root = objectMapper.readTree(LlmJson.extractObject(rawReply));
            if (root == null || !root.isObject()) {
                return chat(rawReply.trim(), usage);
            }
            String intent = text(root.get("intent"));
            if (intent != null && !intent.isBlank()) {
                return new OffFlowDecision(intent.trim(), objectOf(root, "extractedSlots"),
                        objectOf(root, "mentions"), null, usage);
            }
            String reply = text(root.get("reply"));
            return chat((reply == null || reply.isBlank()) ? FALLBACK_REPLY : reply, usage);
        } catch (Exception e) {
            // Aksar JSON token-cap pe beech string me truncate ho jaata -> raw braces dikhane ke bajaye
            // sirf "reply" value nikaal lo; na mile to safe fallback. User ko kabhi raw JSON na dikhe.
            log.warn("[OFFFLOW] parse failed, salvaging reply: {}", e.getMessage());
            return chat(salvageReply(rawReply), usage);
        }
    }

    // Truncated/malformed JSON se "reply":"..." ki value bachao (closing quote na mile to jo bacha hai wahi).
    private String salvageReply(String raw) {
        if (raw == null) {
            return FALLBACK_REPLY;
        }
        int idx = raw.indexOf("\"reply\"");
        int colon = (idx < 0) ? -1 : raw.indexOf(':', idx);
        int open = (colon < 0) ? -1 : raw.indexOf('"', colon + 1);
        if (open < 0) {
            return FALLBACK_REPLY;
        }
        String rest = raw.substring(open + 1);
        int end = -1;
        for (int i = 0; i < rest.length(); i++) {
            if (rest.charAt(i) == '"' && (i == 0 || rest.charAt(i - 1) != '\\')) {
                end = i;
                break;
            }
        }
        String value = (end >= 0 ? rest.substring(0, end) : rest)
                .replace("\\n", "\n").replace("\\\"", "\"").replace("\\t", "\t").trim();
        return value.isBlank() ? FALLBACK_REPLY : value;
    }

    private OffFlowDecision chat(String reply, TokenUsage usage) {
        return new OffFlowDecision(null, Map.of(), Map.of(), reply, usage);
    }

    private Map<String, Object> objectOf(JsonNode root, String field) {
        JsonNode node = root.get(field);
        return (node != null && node.isObject()) ? objectMapper.convertValue(node, MAP_TYPE) : Map.of();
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
                        + " | COLLECT: " + slotNames(context.intentExtractableSlots().get(intent.name()))
                        + " | HINT: " + slotNames(context.hintableSlots().get(intent.name())))
                .collect(Collectors.joining("\n"));
        return intents.isBlank() ? "(none)" : intents;
    }

    private String slotNames(List<SlotDefinition> slots) {
        if (slots == null || slots.isEmpty()) {
            return "(none)";
        }
        return slots.stream().map(SlotDefinition::name).collect(Collectors.joining(", "));
    }

    private String text(JsonNode node) {
        return (node == null || node.isNull() || !node.isString()) ? null : node.asString();
    }

}
