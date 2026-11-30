package in.healthconnect.ai.flow.model;

public record OptionsConfig(
        OptionSource source,
        String tool,
        String step,
        String path
) {
}