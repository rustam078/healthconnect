package in.healthconnect.ai.intent.flow;

public enum ValueSource {
    SLOT,         // value comes from a collected slot
    STEP_OUTPUT,  // value comes from a prior step's saved output
    CONSTANT      // a fixed, hardcoded value set in the flow config
}