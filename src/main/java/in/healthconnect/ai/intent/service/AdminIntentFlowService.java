package in.healthconnect.ai.intent.service;

import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// Admin CRUD for the new (typed, versioned) intent flows. The request body IS the flow JSON - the intent
// and version are read from inside it (no separate request DTO). Every create/update validates the JSON
// first, so a broken flow is never stored. Soft-delete via is_deleted.
@Service
public class AdminIntentFlowService {

    private final AiIntentFlowRepository flowRepository;
    private final AiIntentRepository intentRepository;
    private final FlowDefinitionValidator validator;

    public AdminIntentFlowService(AiIntentFlowRepository flowRepository, AiIntentRepository intentRepository,
                                  FlowDefinitionValidator validator) {
        this.flowRepository = flowRepository;
        this.intentRepository = intentRepository;
        this.validator = validator;
    }

    public List<AiIntentFlow> findAll() {
        return flowRepository.findAll();
    }

    public AiIntentFlow create(String flowJson) {
        FlowDefinition definition = validator.validate(flowJson);
        return flowRepository.save(apply(new AiIntentFlow(), definition, flowJson, true));
    }

    public AiIntentFlow update(Integer id, String flowJson) {
        FlowDefinition definition = validator.validate(flowJson);
        AiIntentFlow flow = get(id);
        boolean active = flow.getActive() == null || flow.getActive();   // update keeps the current flag
        return flowRepository.save(apply(flow, definition, flowJson, active));
    }

    public void delete(Integer id) {
        AiIntentFlow flow = get(id);
        flow.setDeleted(true);
        flowRepository.save(flow);
    }

    private AiIntentFlow get(Integer id) {
        return flowRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Intent flow not found: " + id));
    }

    private AiIntentFlow apply(AiIntentFlow flow, FlowDefinition definition, String flowJson, boolean active) {
        flow.setIntent(intentByName(definition.intent()));
        flow.setVersion(definition.version() == null ? 1 : definition.version());
        flow.setFlowDefinition(flowJson);
        flow.setActive(active);
        return flow;
    }

    private AiIntent intentByName(String name) {
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "flow 'intent' is required");
        }
        return intentRepository.findByName(name)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Intent not found: " + name));
    }
}
