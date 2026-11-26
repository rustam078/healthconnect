package in.healthconnect.ai.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

// The gate every tool call goes through: find the tool (DB) -> check required inputs (schema) ->
// find its handler -> run it -> return a result. The engine never calls a handler directly; it goes
// through here so inputs are validated and failures are handled the same way everywhere.
@Service
public class ToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(ToolExecutor.class);

    private final AiToolRepository toolRepository;
    private final ToolRegistry registry;
    private final HttpToolExecutor httpToolExecutor;
    private final ObjectMapper objectMapper;

    public ToolExecutor(AiToolRepository toolRepository, ToolRegistry registry,
                        HttpToolExecutor httpToolExecutor, ObjectMapper objectMapper) {
        this.toolRepository = toolRepository;
        this.registry = registry;
        this.httpToolExecutor = httpToolExecutor;
        this.objectMapper = objectMapper;
    }

    // Run a tool by name with the given inputs, through the full gate.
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
        // A write tool runs only once the user has confirmed (the flow sets __confirmed after CONFIRM).
        if (tool.isConfirmRequired() && !"true".equals(String.valueOf(inputs.get("__confirmed")))) {
            return fail("this tool needs confirmation first");
        }
        return runByType(tool, inputs);
    }

    // HTTP tools run from their DB definition; CODE tools run a named Spring handler.
    private ToolResult runByType(AiTool tool, Map<String, Object> inputs) {
        if ("HTTP".equalsIgnoreCase(tool.getHandlerType())) {
            return runSafely(tool.getName(), () -> httpToolExecutor.run(tool, inputs));
        }
        ToolHandler handler = registry.find(tool.getName());
        if (handler == null) {
            return fail("no handler registered for tool: " + tool.getName());
        }
        return runSafely(tool.getName(), () -> handler.execute(inputs));
    }

    // Run the work, turning its output (or any failure) into a ToolResult - never throws.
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

    // Return the first required key (from the input schema) that is missing/blank, or null if all present.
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
