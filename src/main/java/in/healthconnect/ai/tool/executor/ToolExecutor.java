package in.healthconnect.ai.tool.executor;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.dto.ToolResult;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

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
        String validationError = validateInputs(tool.getInputSchema(), inputs);
        if (validationError != null) {
            return fail(validationError);
        }
        if (tool.isConfirmRequired() && !"true".equals(String.valueOf(inputs.get("__confirmed")))) {
            return fail("this tool needs confirmation first");
        }
        return project(runByType(tool, inputs), tool.getOutputSchema());
    }

    // Output ko schema ke declared item fields tak trim karo (LLM input chhota). Blank/no-properties schema = no-op.
    private ToolResult project(ToolResult result, String outputSchema) {
        if (!result.ok() || result.output() == null || outputSchema == null || outputSchema.isBlank()) {
            return result;
        }
        Set<String> keep = schemaFieldNames(outputSchema);
        return keep.isEmpty() ? result : new ToolResult(true, projectValue(result.output(), keep), result.message());
    }

    // Schema ke item object ke property naam: array -> items.properties, warna properties. Bad schema -> empty (no-op).
    private Set<String> schemaFieldNames(String outputSchema) {
        try {
            JsonNode root = objectMapper.readTree(outputSchema);
            JsonNode item = "array".equals(root.path("type").asString()) ? root.path("items") : root;
            Set<String> names = new LinkedHashSet<>();
            for (String name : item.path("properties").propertyNames()) {
                names.add(name);
            }
            return names;
        } catch (Exception e) {
            return Set.of();
        }
    }

    @SuppressWarnings("unchecked")
    private Object projectValue(Object value, Set<String> keep) {
        if (value instanceof Collection<?> list) {
            return list.stream().map(item -> projectValue(item, keep)).toList();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            ((Map<String, Object>) map).forEach((k, v) -> {
                if (keep.contains(k)) {
                    out.put(k, v);
                }
            });
            return out;
        }
        return value;   // scalar — jaise ka taisa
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
//    private String firstMissingRequired(String schemaJson, Map<String, Object> inputs) {
//        if (schemaJson == null || schemaJson.isBlank()) {
//            return null;
//        }
//        try {
//            JsonNode required = objectMapper.readTree(schemaJson).path("required");
//            for (JsonNode keyNode : required) {
//                String key = keyNode.asString();
//                Object value = inputs.get(key);
//                if (value == null || value.toString().isBlank()) {
//                    return key;
//                }
//            }
//        } catch (Exception e) {
//            log.warn("[FLOW·ai][tool] bad input schema: {}", e.getMessage());
//        }
//        return null;
//    }
    private String validateInputs(String schemaJson, Map<String, Object> inputs) {

        if (schemaJson == null || schemaJson.isBlank()) {
            return "tool input schema is not configured";
        }

        try {
            JsonNode schema = objectMapper.readTree(schemaJson);

            if (!"object".equals(schema.path("type").asString())) {
                return "invalid tool input schema: root must be object";
            }

            JsonNode properties = schema.path("properties");

            // Check unknown fields
            for (String key : inputs.keySet()) {
                if (key.startsWith("__")) {
                    continue;
                }

                if (!properties.has(key)) {
                    return "unknown input field: " + key;
                }
            }

            // Check required fields
            for (JsonNode requiredNode : schema.path("required")) {
                String key = requiredNode.asString();
                Object value = inputs.get(key);

                if (value == null || value.toString().isBlank()) {
                    return "missing required input: " + key;
                }
            }

            // Check field types and formats
            var fields = properties.propertyNames();

            for (String key : fields) {
                Object value = inputs.get(key);

                if (value == null) {
                    continue;
                }

                JsonNode fieldSchema = properties.path(key);
                String type = fieldSchema.path("type").asString();

                String error = validateField(key, value, type, fieldSchema);

                if (error != null) {
                    return error;
                }
            }

            return null;

        } catch (Exception e) {
            log.error("[TOOL] Input schema validation failed", e);
            return "invalid tool input schema";
        }
    }

    private String validateField(
            String key,
            Object value,
            String type,
            JsonNode schema
    ) {
        boolean valid = switch (type) {
            case "string" -> value instanceof String;
            case "integer" -> value instanceof Number
                    && new java.math.BigDecimal(value.toString()).stripTrailingZeros().scale() <= 0;
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof Collection<?>;
            default -> false;
        };

        if (!valid) {
            return "invalid type for '" + key + "': expected " + type;
        }

        if ("date".equals(schema.path("format").asString())) {
            try {
                java.time.LocalDate.parse(value.toString());
            } catch (Exception e) {
                return "invalid date format for '" + key + "': expected yyyy-MM-dd";
            }
        }

        return null;
    }
    private ToolResult fail(String message) {
        log.info("[FLOW·ai][tool] blocked: {}", message);
        return new ToolResult(false, null, message);
    }
}
