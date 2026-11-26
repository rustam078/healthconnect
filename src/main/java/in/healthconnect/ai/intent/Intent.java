package in.healthconnect.ai.intent;

// The kinds of things a patient can ask the assistant. Step-1 only *detects* these - no action
// is taken yet. GENERAL = greeting or anything that isn't one of the specific tasks.
public enum Intent {

    BOOK_APPOINTMENT("wants to book or schedule a new doctor appointment"),
    MY_APPOINTMENTS("asks about their existing or upcoming appointments"),
    MY_REPORTS("asks about their lab reports or test results"),
    GENERAL("general chat, a greeting, or anything not covered above");

    private final String description;

    Intent(String description) {
        this.description = description;
    }

    // Used inside the prompt so the model knows what each key means.
    public String description() {
        return description;
    }
}
