package in.healthconnect.ai.observe;

// A step to audit, passed as one object (so the recorder method stays within the param limit).
public record AiStepRecord(Integer runId, int stepNo, String stepName, String input, String output) {
}
