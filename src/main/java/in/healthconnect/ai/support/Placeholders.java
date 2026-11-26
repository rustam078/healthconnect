package in.healthconnect.ai.support;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Fills {{name}} placeholders in a template with values from a map. Shared by the HTTP tool executor
// (query/body templates) and the flow engine (tool-input + message templates).
public final class Placeholders {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)}}");

    private Placeholders() {
    }

    public static String fill(String template, Map<String, Object> values) {
        if (template == null) {
            return "";
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            Object value = values.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value.toString()));
        }
        matcher.appendTail(out);
        return out.toString();
    }
}
