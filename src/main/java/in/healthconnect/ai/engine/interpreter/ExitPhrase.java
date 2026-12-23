package in.healthconnect.ai.engine.interpreter;

import java.util.Locale;
import java.util.Set;

// Chhota helper: user "bas / done / thanks / bye" bol ke QA ya agent se bahar aana chahta hai ya nahi.
// Poora message chhota ho aur SAB shabd exit-words hon tabhi exit (taaki "kya nahi kha sakta" exit na ho).
public final class ExitPhrase {

    private static final int MAX_EXIT_WORDS = 3;
    private static final Set<String> EXIT_WORDS = Set.of(
            "bas", "done", "thanks", "thank", "bye", "exit", "khatam", "cancel", "finish");
    // "ok"/"nahi" akele exit NAHI (wo agent ke sawaal ka accept/decline ho sakte); exit-word ke saath
    // ignore ho jaate hain ("ok bye" = exit). Warna active agent me "ok" galti se exit kar deta tha.
    private static final Set<String> FILLER = Set.of("ok", "okay", "nahi", "please", "pls");

    private ExitPhrase() {
    }

    public static boolean isExit(String message) {
        if (message == null) {
            return false;
        }
        String[] words = message.toLowerCase(Locale.ENGLISH).replaceAll("[^a-z\\s]", " ").trim().split("\\s+");
        if (words.length == 0 || words.length > MAX_EXIT_WORDS) {
            return false;
        }
        boolean sawExit = false;
        for (String word : words) {
            if (word.isBlank() || FILLER.contains(word)) {
                continue;
            }
            if (!EXIT_WORDS.contains(word)) {
                return false;
            }
            sawExit = true;
        }
        return sawExit;
    }
}
