package in.healthconnect.ai.support.adapter;

// A per-thread token override. The admin tool-test sets a patient token here so the tool's HTTP call
// runs AS that patient (even though an admin triggered the test). Always cleared in a finally block.
public final class TokenOverride {

    private static final ThreadLocal<String> TOKEN = new ThreadLocal<>();

    private TokenOverride() {
    }

    public static void set(String token) {
        TOKEN.set(token);
    }

    public static String get() {
        return TOKEN.get();
    }

    public static void clear() {
        TOKEN.remove();
    }
}
