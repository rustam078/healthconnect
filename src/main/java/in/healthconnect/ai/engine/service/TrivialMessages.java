package in.healthconnect.ai.engine.service;

import java.util.Set;

// Bina LLM ke pehchaane jaane wale trivial messages. Abhi sirf pure greeting - taaki "hi"/"hello" pe
// koi LLM call na ho aur turant static jawab mile. Asli content wala message (jaise "hi mera sar dard")
// greeting NAHI maana jaata - wo normal interpreter ke paas jaata hai.
final class TrivialMessages {

    private TrivialMessages() {
    }

    private static final int MAX_GREETING_WORDS = 3;

    private static final Set<String> GREETING_WORDS = Set.of(
            "hi", "hii", "hiii", "hello", "helo", "hey", "heya", "yo", "hola", "there",
            "namaste", "namaskar", "salaam", "salam", "good", "morning", "afternoon", "evening", "gm"
    );

    // true tabhi jab poora message sirf greeting shabdon se bana ho (e.g. "hi", "hello there",
    // "good morning"). Koi bhi non-greeting shabd ya 3 se zyada shabd ho to false.
    static boolean isGreeting(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String[] words = message.toLowerCase().replaceAll("[^a-z\\s]", " ").trim().split("\\s+");
        if (words.length == 0 || words.length > MAX_GREETING_WORDS) {
            return false;
        }
        boolean sawGreetingWord = false;
        for (String word : words) {
            if (word.isBlank()) {
                continue;
            }
            if (!GREETING_WORDS.contains(word)) {
                return false;
            }
            sawGreetingWord = true;
        }
        return sawGreetingWord;
    }
}
