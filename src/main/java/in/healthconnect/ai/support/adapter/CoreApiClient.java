package in.healthconnect.ai.support.adapter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;

// The ONE place the AI module talks to the core app - over its HTTP REST API, never by calling core
// services directly. The method/URL/query/body all come from the tool's DB row (nothing hardcoded).
// This keeps the AI module decoupled; later this client can be swapped for an MCP client. The
// caller's auth token is forwarded, so core applies its normal security to the call.
@Component
public class CoreApiClient {

    private final String defaultBaseUrl;
    private final RestClient defaultClient;

    public CoreApiClient(@Value("${app.ai.core-base-url:http://localhost:8080}") String defaultBaseUrl) {
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultClient = RestClient.builder().baseUrl(defaultBaseUrl).build();
    }

    // Make one HTTP call described entirely by the caller (from the tool definition) and return JSON.
    // pathWithQuery already has its {name} placeholders filled (query string included).
    public JsonNode exchange(String method, String baseUrl, String pathWithQuery, Object body) {
        RestClient client = clientFor(baseUrl);
        RestClient.RequestBodySpec spec = client
                .method(HttpMethod.valueOf(method.toUpperCase()))
                .uri(uriBuilder -> {
                    int q = pathWithQuery.indexOf('?');
                    if (q >= 0) {
                        uriBuilder.path(pathWithQuery.substring(0, q)).query(pathWithQuery.substring(q + 1));
                    } else {
                        uriBuilder.path(pathWithQuery);
                    }
                    return uriBuilder.build();
                })
                .headers(this::forwardAuth);
        if (body != null) {
            spec = spec.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        return spec.retrieve().body(JsonNode.class);
    }

    private RestClient clientFor(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank() || baseUrl.equals(defaultBaseUrl)) {
            return defaultClient;
        }
        return RestClient.builder().baseUrl(baseUrl).build();
    }

    // Pass the current request's Authorization header through to the core call.
    private void forwardAuth(HttpHeaders headers) {
        String token = currentAuthHeader();
        if (token != null) {
            headers.set(HttpHeaders.AUTHORIZATION, token);
        }
    }

    private String currentAuthHeader() {
        // A test override (patient token) wins over the current request's token, if set.
        String override = TokenOverride.get();
        if (override != null && !override.isBlank()) {
            return "Bearer " + override.replaceFirst("(?i)^Bearer\\s+", "");
        }
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        }
        return null;
    }
}
