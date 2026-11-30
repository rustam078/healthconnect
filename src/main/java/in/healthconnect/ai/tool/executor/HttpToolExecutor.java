package in.healthconnect.ai.tool.executor;
import in.healthconnect.ai.tool.entity.AiTool;

import in.healthconnect.ai.support.adapter.CoreApiClient;
import in.healthconnect.ai.support.Placeholders;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

// Runs an API tool from its ai_tool row. GET: fill the url's {name} placeholders from the inputs (the
// query is in the url). POST/PUT: send the inputs (the schema's properties) as the JSON body. Internal
// keys (starting __) are never sent. Returns the data at result_path. Nothing is hardcoded.
@Service
public class HttpToolExecutor {

    private final CoreApiClient coreApiClient;
    private final ObjectMapper objectMapper;

    public HttpToolExecutor(CoreApiClient coreApiClient, ObjectMapper objectMapper) {
        this.coreApiClient = coreApiClient;
        this.objectMapper = objectMapper;
    }

    public Object run(AiTool tool, Map<String, Object> inputs) {
        String url = Placeholders.fillSingle(tool.getEndpoint(), inputs);
        Object body = hasBody(tool.getHttpMethod()) ? bodyFrom(inputs) : null;
        JsonNode response = coreApiClient.exchange(tool.getHttpMethod(), tool.getBaseUrl(), url, body);
        return extractResult(response, tool.getResultPath());
    }

    private boolean hasBody(String method) {
        return method != null && !method.equalsIgnoreCase("GET");
    }

    // The POST body is the inputs (the input-schema properties), minus internal keys like __confirmed.
    private Map<String, Object> bodyFrom(Map<String, Object> inputs) {
        Map<String, Object> body = new LinkedHashMap<>();
        inputs.forEach((key, value) -> {
            if (!key.startsWith("__")) {
                body.put(key, value);
            }
        });
        return body;
    }

    // Return the data at result_path (dot path) as plain Java; whole response if no path.
    private Object extractResult(JsonNode response, String resultPath) {
        JsonNode node = response;
        if (resultPath != null && !resultPath.isBlank()) {
            for (String step : resultPath.split("\\.")) {
                node = node.path(step);
            }
        }
        return objectMapper.convertValue(node, Object.class);
    }
}
