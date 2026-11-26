package in.healthconnect.ai.tool;

import in.healthconnect.ai.adapter.CoreApiClient;
import in.healthconnect.ai.support.Placeholders;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

// Runs an HTTP tool straight from its ai_tool row: builds the request (query + body + path) by filling
// {{input}} placeholders from the given inputs, calls the core API via CoreApiClient, and returns the
// part of the response the tool cares about (output_schema.resultPath). Nothing (URL/mapping) is
// hardcoded - a new HTTP tool is just a new DB row.
@Service
public class HttpToolExecutor {

    private final CoreApiClient coreApiClient;
    private final ObjectMapper objectMapper;

    public HttpToolExecutor(CoreApiClient coreApiClient, ObjectMapper objectMapper) {
        this.coreApiClient = coreApiClient;
        this.objectMapper = objectMapper;
    }

    // Build and run the HTTP call described by the tool, then return the useful part of the response.
    public Object run(AiTool tool, Map<String, Object> inputs) {
        JsonNode schema = objectMapper.readTree(emptyIfNull(tool.getInputSchema()));
        String endpoint = Placeholders.fill(tool.getEndpoint(), inputs);
        Map<String, String> query = resolveFields(schema.path("query"), inputs, new LinkedHashMap<>());
        Object body = resolveBody(schema.path("body"), inputs);
        JsonNode response = coreApiClient.exchange(tool.getHttpMethod(), tool.getBaseUrl(), endpoint, query, body);
        return extractResult(response, tool.getOutputSchema());
    }

    // Fill each query field's template ({{input}} or a literal) from the inputs.
    private Map<String, String> resolveFields(JsonNode node, Map<String, Object> inputs, Map<String, String> out) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            out.put(field.getKey(), Placeholders.fill(field.getValue().asString(), inputs));
        }
        return out;
    }

    // Build the JSON body from the template; null if the tool has no body.
    private Object resolveBody(JsonNode bodyNode, Map<String, Object> inputs) {
        if (bodyNode.isMissingNode() || bodyNode.isEmpty()) {
            return null;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> field : bodyNode.properties()) {
            body.put(field.getKey(), Placeholders.fill(field.getValue().asString(), inputs));
        }
        return body;
    }

    // Return the data at output_schema.resultPath (dot path) as plain Java (List/Map/scalar), so it
    // round-trips cleanly through the flow's slots. Whole response if no resultPath.
    private Object extractResult(JsonNode response, String outputSchemaJson) {
        JsonNode node = response;
        if (outputSchemaJson != null && !outputSchemaJson.isBlank()) {
            String resultPath = objectMapper.readTree(outputSchemaJson).path("resultPath").asString();
            if (!resultPath.isBlank()) {
                for (String step : resultPath.split("\\.")) {
                    node = node.path(step);
                }
            }
        }
        return objectMapper.convertValue(node, Object.class);
    }

    private String emptyIfNull(String json) {
        return (json == null || json.isBlank()) ? "{}" : json;
    }
}
