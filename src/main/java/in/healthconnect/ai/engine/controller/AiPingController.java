package in.healthconnect.ai.engine.controller;

import in.healthconnect.wrapper.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// First wiring check for the AI module - no LLM yet. Confirms the route and central security work.
@RestController
@RequestMapping("/api/v1/assistant")
public class AiPingController {

    @GetMapping("/ping")
    public ResponseEntity<ApiResponse<Map<String, String>>> ping() {
        return ResponseEntity.ok(ApiResponse.success(Map.of("status", "ai up"), "AI module is up"));
    }
}
