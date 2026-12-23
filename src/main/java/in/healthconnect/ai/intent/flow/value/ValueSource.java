package in.healthconnect.ai.intent.flow.value;

// DataReference ki value kahan se aaye.
public enum ValueSource {
    SLOT,         // collected slot se
    STEP_OUTPUT,  // prior step ke saved output se
    CONSTANT      // flow config me fixed likhi value
}