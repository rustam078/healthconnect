package in.healthconnect.ai.intent.flow.config;

// RESPOND step me ek nested list (jaise medicines/tests) render karne ki config:
// field = kaunsi list, header = uska heading, template = per-item format ({field}), emptyText = khaali par.
public record ListSection(
        String field,
        String header,
        String template,
        String emptyText
) {
}
