package in.healthconnect.ai.tool;

import in.healthconnect.ai.adapter.CoreApiClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Runs an HTTP tool straight from its ai_tool row: builds the request (query + body + path) by filling
// {{input}} placeholders from the given inputs, calls the core API via CoreApiClient, and returns the
// part of the response the tool cares about (output_schema.resultPath). Nothing (URL/mapping) is
// hardcoded - a new HTTP tool is just a new DB row.
@Service
public class HttpToolExecutor {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)}}");

    private final CoreApiClient coreApiClient;
    private final ObjectMapper objectMapper;

    public HttpToolExecutor(CoreApiClient coreApiClient, ObjectMapper objectMapper) {
        this.coreApiClient = coreApiClient;
        this.objectMapper = objectMapper;
    }

    // Build and run the HTTP call described by the tool, then return the useful part of the response.
    public Object run(AiTool tool, Map<String, Object> inputs) {
        JsonNode schema = objectMapper.readTree(emptyIfNull(tool.getInputSchema()));
        String endpoint = fill(tool.getEndpoint(), inputs);
        Map<String, String> query = resolveFields(schema.path("query"), inputs, new LinkedHashMap<>());
        Object body = resolveBody(schema.path("body"), inputs);
        JsonNode response = coreApiClient.exchange(tool.getHttpMethod(), tool.getBaseUrl(), endpoint, query, body);
        return extractResult(response, tool.getOutputSchema());
    }

    // Fill each query field's template ({{input}} or a literal) from the inputs.
    private Map<String, String> resolveFields(JsonNode node, Map<String, Object> inputs, Map<String, String> out) {
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            out.put(field.getKey(), fill(field.getValue().asString(), inputs));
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
            body.put(field.getKey(), fill(field.getValue().asString(), inputs));
        }
        return body;
    }

    // Replace every {{name}} in the template with the matching input value.
    private String fill(String template, Map<String, Object> inputs) {
        if (template == null) {
            return "";
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            Object value = inputs.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value.toString()));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    // Return the node at output_schema.resultPath (dot path), or the whole response if none given.
    private Object extractResult(JsonNode response, String outputSchemaJson) {
        if (outputSchemaJson == null || outputSchemaJson.isBlank()) {
            return response;
        }
        String resultPath = objectMapper.readTree(outputSchemaJson).path("resultPath").asString();
        if (resultPath.isBlank()) {
            return response;
        }
        JsonNode node = response;
        for (String step : resultPath.split("\\.")) {
            node = node.path(step);
        }
        return node;
    }

    private String emptyIfNull(String json) {
        return (json == null || json.isBlank()) ? "{}" : json;
    }
}
