package in.healthconnect.ai.support;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Fills {{name}} placeholders in a template with values from a map. Shared by the HTTP tool executor
// (query/body templates) and the flow engine (tool-input + message templates).
public final class Placeholders {

    private static final Pattern DOUBLE = Pattern.compile("\\{\\{(\\w+)}}");
    private static final Pattern SINGLE = Pattern.compile("\\{(\\w+)}");

    private Placeholders() {
    }

    // Flow layer: {{name}} (used in tool-input and message templates).
    public static String fill(String template, Map<String, Object> values) {
        return replace(template, values, DOUBLE);
    }

    // Tool URL layer: {name} (used in an API tool's endpoint, matching the standard reference style).
    public static String fillSingle(String template, Map<String, Object> values) {
        return replace(template, values, SINGLE);
    }

    private static String replace(String template, Map<String, Object> values, Pattern pattern) {
        if (template == null) {
            return "";
        }
        Matcher matcher = pattern.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            Object value = values.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value.toString()));
        }
        matcher.appendTail(out);
        return out.toString();
    }
}
