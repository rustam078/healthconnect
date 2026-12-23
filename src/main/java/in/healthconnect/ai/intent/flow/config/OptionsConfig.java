package in.healthconnect.ai.intent.flow.config;

import java.util.List;

// SELECT step ke options kahan se: source STEP_OUTPUT -> step + path se list nikaalo; source CONSTANT ->
// inline values list (har value hi id aur label).
public record OptionsConfig(
        OptionSource source,
        String tool,
        String step,
        String path,
        List<String> values
) {
    public OptionsConfig(OptionSource source, String tool, String step, String path) {
        this(source, tool, step, path, null);
    }
}