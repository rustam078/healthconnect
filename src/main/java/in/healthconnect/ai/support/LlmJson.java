package in.healthconnect.ai.support;

// LLM ke JSON output ko saaf karta: ```fences``` hata ke outermost { ... } object nikalta hai, taaki
// aage/peeche ka prose ya trailing ``` ignore ho jaaye. Pehle teen alag-alag cleaners the - ab ek jagah.
public final class LlmJson {

    private LlmJson() {
    }

    // Fence + prose hata ke sirf pehle '{' se aakhri '}' tak ka object; na mile to trimmed text jaisa ka taisa.
    public static String extractObject(String raw) {
        if (raw == null) {
            return "";
        }
        String text = stripFences(raw.trim());
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return (start >= 0 && end > start) ? text.substring(start, end + 1) : text.trim();
    }

    private static String stripFences(String text) {
        if (!text.startsWith("```")) {
            return text;
        }
        String withoutOpen = text.replaceFirst("(?s)^```[a-zA-Z]*\\s*", "");
        int lastFence = withoutOpen.lastIndexOf("```");
        return (lastFence >= 0 ? withoutOpen.substring(0, lastFence) : withoutOpen).trim();
    }
}
