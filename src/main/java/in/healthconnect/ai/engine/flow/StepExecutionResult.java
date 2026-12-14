package in.healthconnect.ai.engine.flow;

/**
 * Outcome returned by a {@link FlowStepExecutor} after executing one {@code FlowStep}.
 */
public record StepExecutionResult(
        Status status,
        String message,
        String error,
        String targetStepId
) {
    public enum Status {
        CONTINUE,
        WAIT_INPUT,
        WAIT_CONFIRMATION,
        COMPLETED,
        FAILED,
        GOTO
    }

    public static StepExecutionResult nextStep() {
        return new StepExecutionResult(Status.CONTINUE, null, null, null);
    }

    public static StepExecutionResult waitInput(String prompt) {
        return new StepExecutionResult(Status.WAIT_INPUT, prompt, null, null);
    }

    public static StepExecutionResult waitConfirmation(String summaryMessage) {
        return new StepExecutionResult(Status.WAIT_CONFIRMATION, summaryMessage, null, null);
    }

    public static StepExecutionResult completed(String finalMessage) {
        return new StepExecutionResult(Status.COMPLETED, finalMessage, null, null);
    }

    public static StepExecutionResult failed(String userMessage, String errorReason) {
        return new StepExecutionResult(Status.FAILED, userMessage, errorReason, null);
    }

    // Jump back to an earlier step (e.g. re-ask the date when no options are available) and show message there.
    public static StepExecutionResult goTo(String targetStepId, String message) {
        return new StepExecutionResult(Status.GOTO, message, null, targetStepId);
    }
}
