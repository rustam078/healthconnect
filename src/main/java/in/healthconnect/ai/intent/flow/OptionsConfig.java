package in.healthconnect.ai.intent.flow;

import java.util.List;

public record OptionsConfig(
        OptionSource source,
        String tool,
        String step,
        String path,

        // CONSTANT source: the inline list of option labels (id = label).
        List<String> values
) {
    // Back-compat for configs/callers defined before CONSTANT options existed.
    public OptionsConfig(OptionSource source, String tool, String step, String path) {
        this(source, tool, step, path, null);
    }
}