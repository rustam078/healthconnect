package in.healthconnect.ai.intent.controller;
import in.healthconnect.ai.intent.dto.IntentRequest;
import in.healthconnect.ai.intent.service.AdminIntentService;

import in.healthconnect.ai.intent.entity.AiIntent;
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

// Admin APIs to manage intents. Under /ai-admin → SETTINGS permission (admin-only). The UI calls these.
@RestController
@RequestMapping("/api/v1/ai-admin/intents")
public class AdminIntentController {

    private final AdminIntentService service;

    public AdminIntentController(AdminIntentService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<AiIntent>>> list() {
        return ResponseEntity.ok(ApiResponse.success(service.findAll(), "ok"));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AiIntent>> create(@RequestBody IntentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.create(request), "created"));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<AiIntent>> update(@PathVariable Integer id, @RequestBody IntentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.update(id, request), "updated"));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<String>> delete(@PathVariable Integer id) {
        service.delete(id);
        return ResponseEntity.ok(ApiResponse.success("deleted", "deleted"));
    }
}
