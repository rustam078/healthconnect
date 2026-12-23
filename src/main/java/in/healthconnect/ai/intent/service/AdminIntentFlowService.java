package in.healthconnect.ai.intent.service;

import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.flow.FlowDefinition;
import in.healthconnect.ai.intent.flow.FlowDefinitionValidator;
import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// Admin CRUD for the typed intent flows. The request body IS the flow JSON - the intent is read from
// inside it (no separate request DTO). Every create/update validates the JSON first, so a broken flow is
// never stored. Soft-delete via is_deleted.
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

    // Ek intent = ek active flow. Pehle se active flow ho to usi ko update karo (naya row nahi); purane
    // active duplicates inactive kar do taaki interpreter ko hamesha ek hi flow mile. @Transactional - dono
    // writes (extras deactivate + naya save) ek saath, warna fail pe intent zero-active-flow reh sakta.
    @Transactional
    public AiIntentFlow create(String flowJson) {
        FlowDefinition definition = validator.validate(flowJson);
        AiIntent intent = intentByName(definition.intent());
        List<AiIntentFlow> actives = flowRepository.findByIntent_IdInAndActiveTrueOrderByIdDesc(List.of(intent.getId()));
        AiIntentFlow target = actives.isEmpty() ? new AiIntentFlow() : deactivateExtras(actives);
        return flowRepository.save(apply(target, definition, flowJson, true));
    }

    // Sabse naya active flow lauta do; baaki active duplicates ko inactive mark karo (purani galti saaf).
    private AiIntentFlow deactivateExtras(List<AiIntentFlow> actives) {
        if (actives.size() > 1) {
            List<AiIntentFlow> extras = actives.subList(1, actives.size());
            extras.forEach(f -> f.setActive(false));
            flowRepository.saveAll(extras);
        }
        return actives.get(0);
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
