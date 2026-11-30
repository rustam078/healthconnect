package in.healthconnect.ai.intent.flow;

// A reference to a value used as a tool input (or filter value):
//  - SLOT        : read slots[key]
//  - STEP_OUTPUT : read stepOutputs[step][key]   (key = the path inside that step's output)
//  - CONSTANT    : use the hardcoded value
public record DataReference(
        ValueSource source,
        String key,
        String step,
        Object value
) {
}