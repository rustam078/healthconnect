package in.healthconnect.ai.flow;

import in.healthconnect.ai.model.ModelGateway;
import in.healthconnect.ai.observe.AiChatHistory;
import in.healthconnect.ai.prompt.AiPrompts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// The flow engine's small LLM helper. Two jobs:
//  pick()   - choose the best option (grounded in a REAL list) for a hint, e.g. symptom -> specialty
//  phrase() - reword a flow question so it sounds like a real assistant (not a fixed script)
// Both fall back gracefully: no model / failure -> a safe default, so the flow never breaks.
@Service
public class FlowLlm {

    private static final Logger log = LoggerFactory.getLogger(FlowLlm.class);

    private final ModelGateway modelGateway;
    private final ObjectMapper objectMapper;
    private final AiChatHistory chatHistory;

    public FlowLlm(ModelGateway modelGateway, ObjectMapper objectMapper, AiChatHistory chatHistory) {
        this.modelGateway = modelGateway;
        this.objectMapper = objectMapper;
        this.chatHistory = chatHistory;
    }

    // Extract any of the given fields (name -> description) the user clearly stated in their message.
    // Returns only the fields found; empty if no model, no message, or nothing clearly provided.
    public Map<String, String> extract(String chatlog,String message, Map<String, String> fields) {
        Map<String, String> found = new LinkedHashMap<>();
        ChatClient chatClient = modelGateway.chatClient();
        if (chatClient == null || message == null || message.isBlank() || fields.isEmpty()) {
            return found;
        }
        StringBuilder list = new StringBuilder();
        fields.forEach((name, meaning) -> list.append("- ").append(name).append(": ").append(meaning).append("\n"));
        String system = AiPrompts.EXTRACT_SLOTS.replace("{fields}", list.toString());
        try {
            JsonNode node = objectMapper.readTree(toJson(call(chatlog,system, message, "{}")));
            for (String name : fields.keySet()) {
                JsonNode value = node.path(name);
                if (!value.isMissingNode() && !value.isNull() && !value.asString().isBlank()) {
                    found.put(name, value.asString());
                }
            }
        } catch (Exception e) {
            log.warn("[FLOW·ai][extract] failed: {}", e.getMessage());
        }
        return found;
    }

    // Keep just the JSON object from a reply that may wrap it in text.
    private String toJson(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return (start >= 0 && end > start) ? text.substring(start, end + 1) : "{}";
    }

    // Best-matching label for the hint, from the options' labelKey values. Falls back to the first.
    public String pick(String hint, List<Map<String, Object>> options, String labelKey) {
        List<String> labels = labelsOf(options, labelKey);
        if (labels.isEmpty()) {
            return "";
        }
        ChatClient chatClient = modelGateway.chatClient();
        if (chatClient == null) {
            return labels.get(0);
        }
        String prompt = AiPrompts.SUGGEST_OPTION
                .replace("{hint}", safe(hint))
                .replace("{options}", String.join("\n", labels));
        String reply = call(null, prompt, safe(hint), "").toUpperCase();
        for (String label : labels) {
            if (reply.contains(label.toUpperCase())) {
                return label;
            }
        }
        return labels.get(0);
    }

    // Understand a free-text reply against a list of options (keyword match already failed). Returns
    // the chosen label, or "" if the model can't tell / there is no model.
    public String choose(String reply, List<String> labels, String suggested) {
        if (labels.isEmpty() || reply == null || reply.isBlank()) {
            return "";
        }
        ChatClient chatClient = modelGateway.chatClient();
        if (chatClient == null) {
            return "";
        }
        String system = AiPrompts.INTERPRET_CHOICE
                .replace("{options}", String.join("\n", labels))
                .replace("{suggested}", suggested == null ? "none" : suggested);
        String answer = call(null, system, reply, "").toUpperCase();
        for (String label : labels) {
            if (answer.contains(label.toUpperCase())) {
                return label;
            }
        }
        return "";
    }

    // A detected request to change an already-set slot: which slot, and the new value the user named (may
    // be blank when they only said "change the doctor" without naming one).
    public record Revision(String slot, String value) {
    }

    // Does the reply ask to CHANGE one of the already-set slots (vs. answering the current question)?
    // slotLines = "key | what it is | current value" per filled slot. Returns the target slot (+ any named
    // value), or null when it is not a change / there is no model. Only a key from the list is accepted.
    public Revision detectRevision(String message, List<String> slotLines) {
        if (message == null || message.isBlank() || slotLines.isEmpty() || modelGateway.chatClient() == null) {
            return null;
        }
        String system = AiPrompts.DETECT_REVISION.replace("{slots}", String.join("\n", slotLines));
        try {
            JsonNode node = objectMapper.readTree(toJson(call(null, system, message, "{}")));
            JsonNode change = node.path("change");
            if (change.isMissingNode() || change.isNull() || change.asString().isBlank()
                    || "none".equalsIgnoreCase(change.asString())) {
                return null;
            }
            JsonNode value = node.path("value");
            String newValue = value.isMissingNode() || value.isNull() ? "" : value.asString();
            return new Revision(change.asString(), "null".equalsIgnoreCase(newValue) ? "" : newValue);
        } catch (Exception e) {
            log.warn("[FLOW·ai][revision] failed: {}", e.getMessage());
            return null;
        }
    }

    // Cross-run memory: which of a previous booking's values to carry into a new one, given the user's
    // message. prior = key->value, fields = key->meaning. Returns only the values to keep/set (empty on
    // no model / failure, so the new booking just asks everything).
    public Map<String, String> carryOver(String message, Map<String, Object> prior, Map<String, String> fields) {
        Map<String, String> kept = new LinkedHashMap<>();
        if (modelGateway.chatClient() == null || prior.isEmpty() || fields.isEmpty()) {
            return kept;
        }
        StringBuilder priorList = new StringBuilder();
        prior.forEach((k, v) -> priorList.append("- ").append(k).append(": ").append(v).append("\n"));
        StringBuilder fieldList = new StringBuilder();
        fields.forEach((k, meaning) -> fieldList.append("- ").append(k).append(": ").append(meaning).append("\n"));
        String system = AiPrompts.CARRY_OVER.replace("{prior}", priorList).replace("{fields}", fieldList);
        try {
            JsonNode node = objectMapper.readTree(toJson(call(null, system, message == null ? "" : message, "{}")));
            for (String name : fields.keySet()) {
                JsonNode value = node.path(name);
                if (!value.isMissingNode() && !value.isNull() && !value.asString().isBlank()) {
                    kept.put(name, value.asString());
                }
            }
        } catch (Exception e) {
            log.warn("[FLOW·ai][carryOver] failed: {}", e.getMessage());
        }
        return kept;
    }

    // Does the reply mean "yes, go ahead" (tolerant of typos / phrasing)? Used as a fallback when the
    // quick keyword check misses it. False on no model / failure, so the flow stays safe (re-asks).
    public boolean isAffirmative(String message) {
        if (message == null || message.isBlank() || modelGateway.chatClient() == null) {
            return false;
        }
        return call(null, AiPrompts.IS_AFFIRMATIVE, message, "NO").trim().toUpperCase().startsWith("YES");
    }

    // A short, on-topic answer to a mid-flow doubt (e.g. "what is dermatology?"). Empty on no model /
    // failure, so the caller can just re-ask the flow question.
    public String answer(String question) {
        if (question == null || question.isBlank() || modelGateway.chatClient() == null) {
            return "";
        }
        return call(null, AiPrompts.GENERAL_CHAT, question, "").trim();
    }

    // Reword a question to sound natural. Falls back to the original question (no model / failure).
    public String phrase(String question) {
        if (question == null || question.isBlank()) {
            return question;
        }
        ChatClient chatClient = modelGateway.chatClient();
        if (chatClient == null) {
            return question;
        }
        String reply = call(null, AiPrompts.PHRASE_QUESTION, question, question).trim();
        return reply.isBlank() ? question : reply;
    }

    // One LLM call; returns the fallback on any failure.
    private String call(String chatlog,String system, String user, String fallback) {
        try {
            ChatClient chatClient = modelGateway.chatClient();
            String reply = chatClient.prompt().system(system).messages(chatHistory.toAiContext(chatlog, 10)).user(user).call().content();
            return reply == null ? fallback : reply;
        } catch (Exception e) {
            log.warn("[FLOW·ai][llm] call failed: {}", e.getMessage());
            return fallback;
        }
    }

    private List<String> labelsOf(List<Map<String, Object>> options, String labelKey) {
        List<String> labels = new ArrayList<>();
        if (options != null) {
            for (Map<String, Object> option : options) {
                Object label = option.get(labelKey);
                if (label != null) {
                    labels.add(label.toString());
                }
            }
        }
        return labels;
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
