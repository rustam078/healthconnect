package in.healthconnect.ai.admin;

import in.healthconnect.ai.flow.AiFlow;
import in.healthconnect.ai.flow.AiFlowRepository;
import in.healthconnect.ai.flow.FlowValidator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

// Admin CRUD for AI flows. Every create/update validates the steps JSON first (FlowValidator), so a
// broken flow never reaches the engine. Soft-delete via is_deleted.
@Service
public class AdminFlowService {

    private final AiFlowRepository flowRepository;
    private final FlowValidator flowValidator;

    public AdminFlowService(AiFlowRepository flowRepository, FlowValidator flowValidator) {
        this.flowRepository = flowRepository;
        this.flowValidator = flowValidator;
    }

    public List<AiFlow> findAll() {
        return flowRepository.findAll();
    }

    public AiFlow create(FlowRequest request) {
        flowValidator.validate(request.definitionJson());
        return flowRepository.save(apply(new AiFlow(), request));
    }

    public AiFlow update(Integer id, FlowRequest request) {
        flowValidator.validate(request.definitionJson());
        return flowRepository.save(apply(get(id), request));
    }

    public void delete(Integer id) {
        AiFlow flow = get(id);
        flow.setDeleted(true);
        flowRepository.save(flow);
    }

    private AiFlow get(Integer id) {
        return flowRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Flow not found: " + id));
    }

    private AiFlow apply(AiFlow flow, FlowRequest request) {
        flow.setIntentName(request.intentName());
        flow.setDefinitionJson(request.definitionJson());
        flow.setEnabled(request.enabled() == null || request.enabled());
        return flow;
    }
}
