package in.healthconnect.ai.engine.interpreter;

import java.util.Locale;
import java.util.Set;

// Chhota helper: user rukey hue flow (paused booking) pe "continue/wapas/aage" bol ke wapas jaana chahta hai.
// Poora message chhota ho aur SAB shabd resume-words hon tabhi true (false trigger se bachne ke liye).
public final class ResumePhrase {

    private static final int MAX_WORDS = 3;
    private static final Set<String> RESUME_WORDS = Set.of(
            "continue", "resume", "wapas", "aage", "badho", "chalo", "proceed", "continu");

    private ResumePhrase() {
    }

    public static boolean isResume(String message) {
        if (message == null) {
            return false;
        }
        String[] words = message.toLowerCase(Locale.ENGLISH).replaceAll("[^a-z\\s]", " ").trim().split("\\s+");
        if (words.length == 0 || words.length > MAX_WORDS) {
            return false;
        }
        boolean sawResume = false;
        for (String word : words) {
            if (word.isBlank()) {
                continue;
            }
            if (!RESUME_WORDS.contains(word)) {
                return false;
            }
            sawResume = true;
        }
        return sawResume;
    }
}
