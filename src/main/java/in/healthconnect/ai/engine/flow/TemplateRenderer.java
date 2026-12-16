package in.healthconnect.ai.engine.flow;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Renders {field} placeholders in a display template from a row's values (missing field -> empty).
// Shared by SELECT option labels and LIST line rendering so the logic lives in one place.
public final class TemplateRenderer {

    private static final Pattern FIELD = Pattern.compile("\\{([^}]+)}");

    private TemplateRenderer() {
    }

    public static String render(String template, Map<?, ?> row) {
        if (template == null) {
            return "";
        }
        Matcher m = FIELD.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object val = row == null ? null : row.get(m.group(1).trim());
            m.appendReplacement(sb, Matcher.quoteReplacement(val == null ? "" : String.valueOf(val)));
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }
}
