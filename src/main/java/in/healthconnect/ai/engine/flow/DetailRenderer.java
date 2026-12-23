package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.intent.flow.config.ListSection;

import java.util.List;
import java.util.Map;

// Ek data OBJECT ko readable text me render karta hai: message me {field} us object se, phir har
// configured list section (jaise medicines/tests) ko per-item template se. RESPOND aur QA dono use karte.
public final class DetailRenderer {

    private DetailRenderer() {
    }

    // object ek Map (deserialized JSON) hona chahiye; warna null (caller emptyMessage dikhaye).
    public static String render(Object object, String message, List<ListSection> sections) {
        if (!(object instanceof Map<?, ?> map)) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        if (message != null && !message.isBlank()) {
            sb.append(TemplateRenderer.render(message, map));
        }
        if (sections != null) {
            for (ListSection section : sections) {
                appendSection(sb, section, map.get(section.field()));
            }
        }
        return sb.toString().strip();
    }

    private static void appendSection(StringBuilder sb, ListSection section, Object listValue) {
        if (section == null) {
            return;
        }
        sb.append("\n\n");
        if (section.header() != null && !section.header().isBlank()) {
            sb.append(section.header());
        }
        List<?> items = (listValue instanceof List<?> list) ? list : List.of();
        if (items.isEmpty()) {
            if (section.emptyText() != null && !section.emptyText().isBlank()) {
                sb.append("\n").append(section.emptyText());
            }
            return;
        }
        for (Object item : items) {
            if (item instanceof Map<?, ?> row && section.template() != null) {
                sb.append("\n").append(TemplateRenderer.render(section.template(), row));
            }
        }
    }
}
