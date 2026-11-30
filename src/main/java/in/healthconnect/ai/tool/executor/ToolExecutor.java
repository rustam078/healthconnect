package in.healthconnect.ai.tool.executor;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.dto.ToolResult;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

// The gate every tool call goes through: find the tool (DB) -> check required inputs (JSON Schema) ->
// confirm-guard (write tools) -> run by type (API or SQL) -> return a result. The engine always comes
// through here, so inputs are validated and failures are handled the same way everywhere (never throws).
@Service
public class ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutor.class);

    private final AiToolRepository toolRepository;
    private final HttpToolExecutor httpToolExecutor;
    private final SqlToolExecutor sqlToolExecutor;
    private final ObjectMapper objectMapper;

    public ToolExecutor(AiToolRepository toolRepository, HttpToolExecutor httpToolExecutor,
                        SqlToolExecutor sqlToolExecutor, ObjectMapper objectMapper) {
        this.toolRepository = toolRepository;
        this.httpToolExecutor = httpToolExecutor;
        this.sqlToolExecutor = sqlToolExecutor;
        this.objectMapper = objectMapper;
    }

    public ToolResult execute(String toolName, Map<String, Object> params) {
        Map<String, Object> inputs = params == null ? Map.of() : params;
        log.info("[FLOW·ai][tool] run {} inputs={}", toolName, inputs);
        AiTool tool = toolRepository.findByNameAndEnabledTrue(toolName).orElse(null);
        if (tool == null) {
            return fail("unknown or disabled tool: " + toolName);
        }
        String missing = firstMissingRequired(tool.getInputSchema(), inputs);
        if (missing != null) {
            return fail("missing required input: " + missing);
        }
        if (tool.isConfirmRequired() && !"true".equals(String.valueOf(inputs.get("__confirmed")))) {
            return fail("this tool needs confirmation first");
        }
        return runByType(tool, inputs);
    }

    // SQL tools run a query; everything else is an API call.
    private ToolResult runByType(AiTool tool, Map<String, Object> inputs) {
        if ("SQL".equalsIgnoreCase(tool.getType())) {
            return runSafely(tool.getName(), () -> sqlToolExecutor.run(tool, inputs));
        }
        return runSafely(tool.getName(), () -> httpToolExecutor.run(tool, inputs));
    }

    private ToolResult runSafely(String toolName, java.util.function.Supplier<Object> work) {
        try {
            Object output = work.get();
            log.info("[FLOW·ai][tool] {} ok", toolName);
            return new ToolResult(true, output, "ok");
        } catch (Exception e) {
            log.warn("[FLOW·ai][tool] {} failed: {}", toolName, e.getMessage());
            return fail("tool failed: " + e.getMessage());
        }
    }

    // Return the first required key (from the input JSON Schema) that is missing/blank, or null if all present.
    private String firstMissingRequired(String schemaJson, Map<String, Object> inputs) {
        if (schemaJson == null || schemaJson.isBlank()) {
            return null;
        }
        try {
            JsonNode required = objectMapper.readTree(schemaJson).path("required");
            for (JsonNode keyNode : required) {
                String key = keyNode.asString();
                Object value = inputs.get(key);
                if (value == null || value.toString().isBlank()) {
                    return key;
                }
            }
        } catch (Exception e) {
            log.warn("[FLOW·ai][tool] bad input schema: {}", e.getMessage());
        }
        return null;
    }

    private ToolResult fail(String message) {
        log.info("[FLOW·ai][tool] blocked: {}", message);
        return new ToolResult(false, null, message);
    }
}
