package in.healthconnect.ai.engine.prompt;

// Per-response output token caps. General/off-topic jawab chhote rakhne ke liye - taaki "cardiology kya
// hai" pe lamba essay na aaye aur token bachein. Flow prompts static hain, un pe koi cap nahi lagta.
public final class ResponseLimits {

    private ResponseLimits() {
    }

    // General chat aur option ki info (jaise "ye specialty kya hai") - 2-4 chhote sentence kaafi hain.
    public static final int GENERAL_ANSWER_TOKENS = 180;

    // Suggestion call sirf ek option ka naam lautata hai - isliye bahut chhota cap.
    public static final int OPTION_PICK_TOKENS = 24;
}
