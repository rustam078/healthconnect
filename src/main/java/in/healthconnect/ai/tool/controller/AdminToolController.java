package in.healthconnect.ai.tool.controller;
import in.healthconnect.ai.tool.service.AdminToolService;
import in.healthconnect.ai.tool.dto.ToolRequest;

import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.dto.ToolResult;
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
import java.util.Map;

// Admin APIs to manage tools (HTTP tool registry). Under /ai-admin → SETTINGS permission (admin-only).
@RestController
@RequestMapping("/api/v1/ai-admin/tools")
public class AdminToolController {

    private final AdminToolService service;

    public AdminToolController(AdminToolService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<AiTool>>> list() {
        return ResponseEntity.ok(ApiResponse.success(service.findAll(), "ok"));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AiTool>> create(@RequestBody ToolRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.create(request), "created"));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<AiTool>> update(@PathVariable Integer id, @RequestBody ToolRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.update(id, request), "updated"));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<String>> delete(@PathVariable Integer id) {
        service.delete(id);
        return ResponseEntity.ok(ApiResponse.success("deleted", "deleted"));
    }

    // Test-run a tool with admin-supplied inputs (through the normal validation + confirm gate).
    @PostMapping("/{id}/test")
    public ResponseEntity<ApiResponse<ToolResult>> test(@PathVariable Integer id,
                                                        @RequestBody Map<String, Object> inputs) {
        ToolResult result = service.test(id, inputs);
        return ResponseEntity.ok(ApiResponse.success(result, result.ok() ? "ok" : result.message()));
    }
}

