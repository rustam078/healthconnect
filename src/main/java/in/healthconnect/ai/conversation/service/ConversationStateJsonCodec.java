package in.healthconnect.ai.conversation.service;

import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.List;
import java.util.Map;

// Conversation-state ki JSON (de)serialization ek hi jagah - corrupt JSON par saaf 500 deta. Service
// sirf business logic rakhe, Jackson ki plumbing yahan (single responsibility).
@Component
@RequiredArgsConstructor
public class ConversationStateJsonCodec {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<OptionItem>> OPTION_LIST_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    public String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to serialize state JSON", e);
        }
    }

    public Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : Collections.unmodifiableMap(parsed);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted state JSON in conversation state", e);
        }
    }

    public List<OptionItem> readOptionList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<OptionItem> parsed = objectMapper.readValue(json, OPTION_LIST_TYPE);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted options JSON in conversation state", e);
        }
    }

    public OptionItem readOption(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, OptionItem.class);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted option JSON in conversation state", e);
        }
    }

    // Type-specific snapshot (jaise PausedFlow) ke liye - what = label jo error message me aata.
    public <T> T read(String json, Class<T> type, String what) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Corrupted " + what + " JSON", e);
        }
    }
}
