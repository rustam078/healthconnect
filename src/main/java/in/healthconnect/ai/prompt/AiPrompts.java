package in.healthconnect.ai.prompt;

// One home for every assistant prompt. Each prompt is its own Text Block ("""...""") constant, so
// the wording lives in one readable place - separate from the logic that uses it. {placeholders}
// are filled at runtime by the caller. Add a new constant here when a new prompt is needed.
public final class AiPrompts {

    private AiPrompts() {
    }

    // Classify a patient's message into one Intent key. {intentKeys} = the key list + their meanings.
    public static final String INTENT_CLASSIFY = """
            You classify a hospital patient's message into ONE intent.
            Reply with ONLY the intent key (e.g. BOOK_APPOINTMENT), no other words.
            Keys:
            {intentKeys}
            """;

    // Pick the best option (e.g. a specialty) for a patient's problem. The list is the REAL options,
    // so the model can only choose what actually exists (no made-up names). {hint} = the problem.
    public static final String SUGGEST_OPTION = """
            A hospital patient says: {hint}
            Choose the SINGLE best option from this list for their problem.
            Reply with ONLY the option name, exactly as written, nothing else.
            Options:
            {options}
            """;
}
