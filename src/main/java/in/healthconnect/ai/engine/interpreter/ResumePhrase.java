package in.healthconnect.ai.engine.interpreter;

import java.util.Locale;
import java.util.Set;

// Chhota helper: user rukey hue flow (paused booking) pe "continue/wapas/aage" bol ke wapas jaana chahta hai.
// Kam-se-kam ek resume-word ho aur baaki sirf filler (bro/karo/ok) hon tabhi true - "continue checking
// appointments" jaise asli request pe false rehta (false trigger se bachne ke liye).
public final class ResumePhrase {

    private static final int MAX_WORDS = 4;
    private static final Set<String> RESUME_WORDS = Set.of(
            "continue", "resume", "wapas", "aage", "badho", "chalo", "proceed", "continu");
    // Polite/filler shabd jo resume intent nahi badalte - inhe ignore kar do.
    private static final Set<String> FILLER = Set.of(
            "bro", "bhai", "yaar", "please", "pls", "na", "karo", "kar", "do", "ok", "okay", "ab");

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
            if (word.isBlank() || FILLER.contains(word)) {
                continue;
            }
            // Word resume-word se SHURU ho (continue/continuebro/continues -> haan; discontinue -> nahi).
            if (RESUME_WORDS.stream().noneMatch(word::startsWith)) {
                return false;
            }
            sawResume = true;
        }
        return sawResume;
    }
}
