package in.healthconnect.ai.intent.controller;
import in.healthconnect.ai.intent.service.AdminIntentFlowService;

import in.healthconnect.ai.intent.entity.AiIntentFlow;
import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// Admin APIs for the new (typed, versioned) intent flows. Create/update validate the flow JSON. The step
// order in the JSON array IS the run order. Admin-only (SETTINGS - gated by the /ai-admin/** rule).
@RestController
@RequestMapping("/api/v1/ai-admin/intent-flows")
public class AdminIntentFlowController {

    private final AdminIntentFlowService service;

    public AdminIntentFlowController(AdminIntentFlowService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<AiIntentFlow>>> list() {
        return ResponseEntity.ok(ApiResponse.success(service.findAll(), "ok"));
    }

    // Body IS the flow JSON (intent + version are read from inside it).
    @PostMapping
    public ResponseEntity<ApiResponse<AiIntentFlow>> create(@RequestBody String flowDefinition) {
        return ResponseEntity.ok(ApiResponse.success(service.create(flowDefinition), "created"));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<AiIntentFlow>> update(@PathVariable Integer id,
                                                            @RequestBody String flowDefinition) {
        return ResponseEntity.ok(ApiResponse.success(service.update(id, flowDefinition), "updated"));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<String>> delete(@PathVariable Integer id) {
        service.delete(id);
        return ResponseEntity.ok(ApiResponse.success("deleted", "deleted"));
    }
}
