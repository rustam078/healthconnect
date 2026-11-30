package in.healthconnect.ai.intent.flow;

public record OptionsConfig(
        OptionSource source,
        String tool,
        String step,
        String path
) {
}