package in.healthconnect.ai.engine.interpreter;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.interpreter.InterpretationValidator.ValidationOutcome;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.IntentInfo;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.SlotDefinition;
import in.healthconnect.ai.engine.prompt.AiPrompts;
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

/**
 * Phase 1 unified message interpreter: performs one LLM call using {@link AiPrompts#MESSAGE_INTERPRET},
 * strictly parses the 6-field JSON contract, and validates it with {@link InterpretationValidator}.
 */
@Service
@RequiredArgsConstructor
public class MessageInterpreter {

    private static final Logger log = LoggerFactory.getLogger(MessageInterpreter.class);
    private static final List<String> REQUIRED_FIELDS = List.of(
            "action", "intent", "slot", "value", "optionId", "extractedSlots"
    );
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final LlmService llmService;
    private final ObjectMapper objectMapper;
    private final InterpretationValidator validator;

    public record InterpretationOutcome(InterpretationResult result, boolean valid, String error, TokenUsage usage) {
        public InterpretationOutcome(InterpretationResult result, boolean valid, String error) {
            this(result, valid, error, TokenUsage.none());
        }
    }

    private record ParseOutcome(InterpretationResult parsed, String error) {
    }

    public InterpretationResult interpret(InterpreterContext context, String userMessage) {
        return interpretDetailed(context, userMessage).result();
    }

    public InterpretationOutcome interpretDetailed(InterpreterContext context, String userMessage) {
        if (userMessage == null || userMessage.isBlank() || context == null) {
            return new InterpretationOutcome(InterpretationResult.unknown(), false, "Empty message or missing context");
        }

        String systemPrompt = buildPrompt(context);
        LlmResponse response;
        try {
            response = llmService.complete(systemPrompt, context.recentHistory(), userMessage);
        } catch (Exception e) {
            log.warn("[INTERPRETER] LLM invocation failed: {}", e.getMessage());
            return new InterpretationOutcome(InterpretationResult.unknown(), false, "Interpreter LLM call failed");
        }

        TokenUsage usage = (response != null && response.usage() != null) ? response.usage() : TokenUsage.none();

        if (response == null || response.reply() == null || response.reply().isBlank()) {
            log.warn("[INTERPRETER] empty LLM response");
            return new InterpretationOutcome(InterpretationResult.unknown(), false, "Empty response from interpreter LLM", usage);
        }

        ParseOutcome parseOutcome = parseJson(response.reply());
        if (parseOutcome.parsed() == null) {
            return new InterpretationOutcome(InterpretationResult.unknown(), false, parseOutcome.error(), usage);
        }

        ValidationOutcome validation = validator.validateDetailed(parseOutcome.parsed(), context);
        log.info("[INTERPRETER] rawAction={} -> validated valid={} action={} intent={} tokens(p/c/t)={}/{}/{}",
                parseOutcome.parsed().action(), validation.valid(),
                validation.result().action(), validation.result().intent(),
                usage.prompt(), usage.completion(), usage.total());
        return new InterpretationOutcome(validation.result(), validation.valid(), validation.error(), usage);
    }

    private String buildPrompt(InterpreterContext context) {
        String availableOptions = formatAvailableOptions(context.availableOptions());

        String allowedIntents = context.allowedIntents().isEmpty()
                ? "(none)"
                : context.allowedIntents().stream()
                .map(i -> formatIntentWithCollectSlots(i, context.intentExtractableSlots().get(i.name()), context.hintableSlots().get(i.name())))
                .collect(Collectors.joining("\n"));

        String pendingSuggestion = context.pendingSuggestion() == null
                ? "null"
                : sanitize(context.pendingSuggestion().id()) + " (" + sanitize(context.pendingSuggestion().label()) + ")";

        String collectedSlots = context.collectedSlots().entrySet().stream()
                .filter(e -> !e.getKey().startsWith(FlowExecutionContext.SELECTION_LABEL_PREFIX))
                .map(e -> sanitize(e.getKey()) + "=" + sanitize(String.valueOf(e.getValue())))
                .collect(Collectors.joining(", "));
        if (collectedSlots.isBlank()) {
            collectedSlots = "(none)";
        }

        String declaredSlots = context.declaredSlots().isEmpty()
                ? "(none)"
                : context.declaredSlots().stream()
                .map(this::sanitize)
                .collect(Collectors.joining(", "));

        return AiPrompts.MESSAGE_INTERPRET
                .replace("{activeIntent}", orNull(sanitize(context.activeIntent())))
                .replace("{currentStepType}", context.currentStepType() == null ? "null" : context.currentStepType().name())
                .replace("{expectedSlot}", orNull(sanitize(context.expectedSlot())))
                .replace("{confirmationPending}", String.valueOf(context.confirmationPending()))
                .replace("{pendingSuggestion}", pendingSuggestion)
                .replace("{collectedSlots}", collectedSlots)
                .replace("{availableOptions}", availableOptions)
                .replace("{allowedIntents}", allowedIntents)
                .replace("{declaredSlots}", declaredSlots);
    }

    private String formatIntentWithCollectSlots(
            IntentInfo intent, List<SlotDefinition> collectSlots, List<SlotDefinition> hintSlots) {
        String base = "- " + sanitize(intent.name()) + ": " + sanitize(intent.description());
        return base + " | COLLECT slots: " + summarizeSlots(collectSlots)
                + " | HINT slots: " + summarizeSlots(hintSlots);
    }

    private String summarizeSlots(List<SlotDefinition> slots) {
        if (slots == null || slots.isEmpty()) {
            return "(none)";
        }
        return slots.stream()
                .map(s -> sanitize(s.name()) + (s.valueType() == null ? "" : " (" + s.valueType().name() + ")"))
                .collect(Collectors.joining(", "));
    }

    private ParseOutcome parseJson(String rawReply) {
        String cleaned = stripCodeFences(rawReply);
        try {
            JsonNode root = objectMapper.readTree(cleaned);
            if (root == null || !root.isObject()) {
                log.warn("[INTERPRETER] LLM output is not a JSON object");
                return new ParseOutcome(null, "LLM output is not a JSON object");
            }
            for (String field : REQUIRED_FIELDS) {
                if (!root.has(field)) {
                    log.warn("[INTERPRETER] missing required JSON field: {}", field);
                    return new ParseOutcome(null, "Missing required JSON field: " + field);
                }
            }

            JsonNode actionNode = root.get("action");
            if (!actionNode.isString() || actionNode.asString().isBlank()) {
                log.warn("[INTERPRETER] invalid or missing action value");
                return new ParseOutcome(null, "Invalid or missing action value");
            }
            InterpretationAction action = InterpretationAction.valueOf(actionNode.asString().trim());

            String intent = readNullableString(root.get("intent"), "intent");
            String slot = readNullableString(root.get("slot"), "slot");
            String value = readNullableString(root.get("value"), "value");
            String optionId = readNullableString(root.get("optionId"), "optionId");

            JsonNode slotsNode = root.get("extractedSlots");
            if (!slotsNode.isObject()) {
                log.warn("[INTERPRETER] extractedSlots must be a JSON object");
                return new ParseOutcome(null, "extractedSlots must be a JSON object");
            }
            Map<String, Object> extractedSlots = objectMapper.convertValue(slotsNode, MAP_TYPE);

            JsonNode mentionsNode = root.get("mentions");
            Map<String, Object> mentions = (mentionsNode != null && mentionsNode.isObject())
                    ? objectMapper.convertValue(mentionsNode, MAP_TYPE)
                    : Map.of();

            return new ParseOutcome(
                    new InterpretationResult(action, intent, slot, value, optionId, extractedSlots, mentions), null);
        } catch (IllegalArgumentException e) {
            log.warn("[INTERPRETER] invalid JSON field value from LLM: {}", e.getMessage());
            return new ParseOutcome(null, "Invalid JSON field value from LLM");
        } catch (Exception e) {
            log.warn("[INTERPRETER] malformed JSON from LLM: {}", e.getMessage());
            return new ParseOutcome(null, "Malformed JSON from LLM");
        }
    }

    private String readNullableString(JsonNode node, String fieldName) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isString()) {
            return node.asString();
        }
        throw new IllegalArgumentException("field '" + fieldName + "' must be a string or null");
    }

    private String stripCodeFences(String text) {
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

    // Show options with the SAME A/B/C letters the user sees, so a letter reply maps to the right option.
    private String formatAvailableOptions(List<InterpreterContext.OptionItem> options) {
        if (options == null || options.isEmpty()) {
            return "(none)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < options.size(); i++) {
            char letter = (char) ('A' + (i % 26));
            sb.append("- ").append(letter).append(") ").append(sanitize(options.get(i).label()))
                    .append("  (id: ").append(sanitize(options.get(i).id())).append(")\n");
        }
        return sb.toString().strip();
    }

    private String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("<CONTEXT_DATA>", "")
                .replace("</CONTEXT_DATA>", "")
                .replace("\r", " ")
                .trim();
    }

    private String orNull(String value) {
        return (value == null || value.isBlank()) ? "null" : value;
    }
}
