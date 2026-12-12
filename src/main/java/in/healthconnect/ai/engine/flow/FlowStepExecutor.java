package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;

/**
 * Strategy interface for executing a single {@link FlowStep} type inside {@link FlowExecutionEngine}.
 */
public interface FlowStepExecutor {

    StepType supportedType();

    StepExecutionResult execute(FlowExecutionContext context, FlowStep step);
}
