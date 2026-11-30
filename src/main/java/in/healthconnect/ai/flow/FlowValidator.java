package in.healthconnect.ai.flow;

import in.healthconnect.ai.tool.AiToolRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

// Checks a flow's definition JSON before it is saved: valid JSON, a non-empty steps array, each step
// has a known type with the fields that type needs, and any tool it references actually exists. On a
// problem it throws 400 with all the messages, so a broken flow never reaches the engine.
@Service
public class FlowValidator {

    private final ObjectMapper objectMapper;
    private final AiToolRepository toolRepository;

    public FlowValidator(ObjectMapper objectMapper, AiToolRepository toolRepository) {
        this.objectMapper = objectMapper;
        this.toolRepository = toolRepository;
    }

    public void validate(String definitionJson) {
        List<String> errors = new ArrayList<>();
        FlowStep[] steps = parse(definitionJson, errors);
        if (steps != null) {
            for (int i = 0; i < steps.length; i++) {
                validateStep(steps[i], i, errors);
            }
        }
        if (!errors.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, String.join("; ", errors));
        }
    }

    private FlowStep[] parse(String json, List<String> errors) {
        if (json == null || json.isBlank()) {
            errors.add("definition is empty");
            return null;
        }
        try {
            JsonNode steps = objectMapper.readTree(json).path("steps");
            if (!steps.isArray() || steps.isEmpty()) {
                errors.add("definition needs a non-empty 'steps' array");
                return null;
            }
            return objectMapper.treeToValue(steps, FlowStep[].class);
        } catch (Exception e) {
            errors.add("invalid JSON: " + e.getMessage());
            return null;
        }
    }

    private void validateStep(FlowStep step, int index, List<String> errors) {
        String type = step.type();
        if (type == null) {
            errors.add(at(index) + "missing type");
            return;
        }
        switch (type) {
            case "ASK" -> {
                req(step.slot(), "slot", index, errors);
                req(step.question(), "question", index, errors);
            }
            case "SUGGEST" -> validateSuggest(step, index, errors);
            case "CHOOSE" -> {
                req(step.slot(), "slot", index, errors);
                req(step.from(), "from", index, errors);
                req(step.question(), "question", index, errors);
            }
            case "TOOL" -> {
                if (req(step.tool(), "tool", index, errors)) {
                    toolMustExist(step.tool(), index, errors);
                }
            }
            case "CONFIRM" -> req(step.summary(), "summary", index, errors);
            case "SAY" -> req(step.message(), "message", index, errors);
            default -> errors.add(at(index) + "unknown type '" + type + "'");
        }
    }

    private void validateSuggest(FlowStep step, int index, List<String> errors) {
        req(step.slot(), "slot", index, errors);
        req(step.from(), "from", index, errors);
        req(step.labelKey(), "labelKey", index, errors);
        req(step.valueKey(), "valueKey", index, errors);
        req(step.question(), "question", index, errors);
        if (req(step.optionsTool(), "optionsTool", index, errors)) {
            toolMustExist(step.optionsTool(), index, errors);
        }
    }

    private boolean req(String value, String field, int index, List<String> errors) {
        if (value == null || value.isBlank()) {
            errors.add(at(index) + "needs '" + field + "'");
            return false;
        }
        return true;
    }

    private void toolMustExist(String toolName, int index, List<String> errors) {
        if (!toolRepository.existsByName(toolName)) {
            errors.add(at(index) + "tool '" + toolName + "' not found");
        }
    }

    private String at(int index) {
        return "step " + (index + 1) + ": ";
    }
}
