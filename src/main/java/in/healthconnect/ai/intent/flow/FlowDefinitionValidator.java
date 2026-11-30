package in.healthconnect.ai.intent.flow;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.HashSet;
import java.util.Set;

// Validates a new-model flow JSON before it is saved, so a broken flow never reaches the engine. Parses
// into FlowDefinition and checks the basics: steps exist, ids are present + unique, every step has a type.
@Service
public class FlowDefinitionValidator {

    private final ObjectMapper objectMapper;

    public FlowDefinitionValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public FlowDefinition validate(String json) {
        if (json == null || json.isBlank()) {
            throw bad("flow definition is empty");
        }
        FlowDefinition definition;
        try {
            definition = objectMapper.readValue(json, FlowDefinition.class);
        } catch (Exception e) {
            throw bad("invalid flow JSON: " + e.getMessage());
        }
        if (definition.steps() == null || definition.steps().isEmpty()) {
            throw bad("flow has no steps");
        }
        Set<String> ids = new HashSet<>();
        for (FlowStep step : definition.steps()) {
            if (step.id() == null || step.id().isBlank()) {
                throw bad("a step is missing its id");
            }
            if (!ids.add(step.id())) {
                throw bad("duplicate step id: " + step.id());
            }
            if (step.type() == null) {
                throw bad("step '" + step.id() + "' has no type");
            }
        }
        return definition;
    }

    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
