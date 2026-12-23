package in.healthconnect.ai.intent.flow.config;

// SELECT/LIST ka option kaise dikhe: labelKey = dikhane wala field, valueKey = id field, template = optional
// format jaise "Dr {name} - {qualification}".
public record DisplayConfig(
        String labelKey,
        String valueKey,
        String template
) {
    public DisplayConfig(String labelKey, String valueKey) {
        this(labelKey, valueKey, null);
    }
}