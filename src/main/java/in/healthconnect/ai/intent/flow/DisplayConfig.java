package in.healthconnect.ai.intent.flow;

public record DisplayConfig(
        String labelKey,
        String valueKey,

        // Optional display format with {field} placeholders (e.g. "Dr {name} — {qualification}"); when set it
        // replaces labelKey as the option's shown text. valueKey is still what gets saved.
        String template
) {
    public DisplayConfig(String labelKey, String valueKey) {
        this(labelKey, valueKey, null);
    }
}