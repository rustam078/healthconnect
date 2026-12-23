package in.healthconnect.ai.intent.flow.value;

// Ek value ka reference: slot se (SLOT, key = slot naam), prior step ke output se (STEP_OUTPUT, step + key),
// ya fixed value (CONSTANT, value). TOOL input aur SELECT filter isse value nikaalte hain.
public record DataReference(
        ValueSource source,
        String key,
        String step,
        Object value
) {
}