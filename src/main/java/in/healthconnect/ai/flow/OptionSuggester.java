package in.healthconnect.ai.flow;

import in.healthconnect.ai.model.ModelGateway;
import in.healthconnect.ai.prompt.AiPrompts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// Asks the LLM to pick the best option (by label) for a hint, from a REAL list of options. Grounded:
// the model can only choose a name that exists in the list (no hallucinated specialty). If there is
// no model or the reply is unclear, falls back to the first option.
@Service
public class OptionSuggester {

    private static final Logger log = LoggerFactory.getLogger(OptionSuggester.class);

    private final ModelGateway modelGateway;

    public OptionSuggester(ModelGateway modelGateway) {
        this.modelGateway = modelGateway;
    }

    // Return the best-matching label for the hint, chosen from the options' labelKey values.
    public String pick(String hint, List<Map<String, Object>> options, String labelKey) {
        List<String> labels = labelsOf(options, labelKey);
        if (labels.isEmpty()) {
            return "";
        }
        ChatClient chatClient = modelGateway.chatClient();
        if (chatClient == null) {
            return labels.get(0);
        }
        String reply = ask(chatClient, hint, labels);
        String upper = reply.toUpperCase();
        for (String label : labels) {
            if (upper.contains(label.toUpperCase())) {
                return label;
            }
        }
        return labels.get(0);
    }

    private String ask(ChatClient chatClient, String hint, List<String> labels) {
        String prompt = AiPrompts.SUGGEST_OPTION
                .replace("{hint}", hint == null ? "" : hint)
                .replace("{options}", String.join("\n", labels));
        try {
            String reply = chatClient.prompt().system(prompt).user(hint == null ? "" : hint).call().content();
            return reply == null ? "" : reply;
        } catch (Exception e) {
            log.warn("[FLOW·ai][suggest] model call failed: {}", e.getMessage());
            return "";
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
}
