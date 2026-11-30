package in.healthconnect.ai.admin;

import in.healthconnect.ai.flow.AiFlow;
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

// Admin APIs to manage flows (intent -> steps). Create/update validate the steps JSON. The step order
// in the JSON array IS the run order, so reordering here reorders the flow. Admin-only (SETTINGS).
@RestController
@RequestMapping("/api/v1/ai-admin/flows")
public class AdminFlowController {

    private final AdminFlowService service;

    public AdminFlowController(AdminFlowService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<AiFlow>>> list() {
        return ResponseEntity.ok(ApiResponse.success(service.findAll(), "ok"));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AiFlow>> create(@RequestBody FlowRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.create(request), "created"));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<AiFlow>> update(@PathVariable Integer id, @RequestBody FlowRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.update(id, request), "updated"));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<String>> delete(@PathVariable Integer id) {
        service.delete(id);
        return ResponseEntity.ok(ApiResponse.success("deleted", "deleted"));
    }
}
