package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.intent.flow.value.ValueType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Tool ke OUTPUT schema se SELECT ki match-type nikaalta: matched field ka JSON-Schema "format" padhke
// time -> TIME, date -> DATE. Yahi "single source of truth" hai - flow me manual valueType ki zarurat nahi.
// Koi schema/format na mile to null (caller manual valueType pe fallback kare). Parse fail -> null.
public final class SchemaFormats {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private SchemaFormats() {
    }

    // outputSchema = producer tool ka output JSON Schema. childrenPath = sub-list field (jaise "slots"),
    // null ho to option khud scalar hai. Return: TIME / DATE, ya null.
    public static ValueType matchType(String outputSchemaJson, String childrenPath) {
        if (outputSchemaJson == null || outputSchemaJson.isBlank()) {
            return null;
        }
        try {
            JsonNode item = itemSchema(MAPPER.readTree(outputSchemaJson));   // array -> ek option ka schema
            JsonNode matched = (childrenPath == null || childrenPath.isBlank())
                    ? item                                                    // scalar option khud
                    : itemSchema(item.path("properties").path(childrenPath)); // sub-list ke items
            return fromFormat(matched.path("format").asString(""));
        } catch (Exception e) {
            return null;
        }
    }

    // type=array ho to uske items ka schema; warna khud (object/scalar).
    private static JsonNode itemSchema(JsonNode node) {
        return "array".equals(node.path("type").asString("")) ? node.path("items") : node;
    }

    private static ValueType fromFormat(String format) {
        return switch (format.toLowerCase()) {
            case "time" -> ValueType.TIME;
            case "date" -> ValueType.DATE;
            default -> null;
        };
    }
}
