package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.observe.AiRunRecorder;
import in.healthconnect.ai.observe.AiStepRecord;
import in.healthconnect.ai.support.Placeholders;
import in.healthconnect.ai.tool.ToolExecutor;
import in.healthconnect.ai.tool.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

// The generic flow engine. It walks an intent's steps (from the DB): ASK pauses for the user, TOOL
// runs a tool via the gate, SAY sets the reply. State (slots + step) lives on the run, so a flow can
// span many turns - pause on ASK, resume with the user's next message. Read-only for now.
@Service
public class AiFlowEngine {

    private static final Logger log = LoggerFactory.getLogger(AiFlowEngine.class);

    private final AiFlowRepository flowRepository;
    private final FlowRunStore store;
    private final ToolExecutor toolExecutor;
    private final AiRunRecorder recorder;

    public AiFlowEngine(AiFlowRepository flowRepository, FlowRunStore store,
                        ToolExecutor toolExecutor, AiRunRecorder recorder) {
        this.flowRepository = flowRepository;
        this.store = store;
        this.toolExecutor = toolExecutor;
        this.recorder = recorder;
    }

    public boolean hasFlow(String intentName) {
        return flowRepository.findByIntentNameAndEnabledTrue(intentName).isPresent();
    }

    public boolean canResume(Integer runId) {
        return runId != null && store.isAwaiting(runId);
    }

    // Begin an intent's flow on a fresh run.
    public FlowResult start(Integer runId, String intentName) {
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(intentName).orElseThrow();
        AiFlowRun run = store.load(runId);
        store.init(run, intentName);
        log.info("[FLOW·ai][run={}] flow start intent={}", runId, intentName);
        return runSteps(run, flow);
    }

    // Continue a paused flow: the user's message answers the slot we were waiting for.
    public FlowResult resume(Integer runId, String answer) {
        AiFlowRun run = store.load(runId);
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(run.getIntentName()).orElseThrow();
        Map<String, Object> slots = store.readSlots(run);
        if (run.getAwaitingSlot() != null) {
            slots.put(run.getAwaitingSlot(), answer);
            log.info("[FLOW·ai][run={}] slot {} = \"{}\"", runId, run.getAwaitingSlot(), answer);
        }
        run.setAwaitingSlot(null);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // Walk steps from the current position; pause on the first unfilled ASK, else finish.
    private FlowResult runSteps(AiFlowRun run, AiFlow flow) {
        FlowStep[] steps = store.parseSteps(flow);
        Map<String, Object> slots = store.readSlots(run);
        for (int index = run.getCurrentStep(); index < steps.length; index++) {
            FlowStep step = steps[index];
            if ("ASK".equals(step.type()) && !slots.containsKey(step.slot())) {
                store.pause(run, index, step.slot(), slots);
                log.info("[FLOW·ai][run={}] ask {}", run.getId(), step.slot());
                return new FlowResult(run.getId(), run.getIntentName(), "AWAITING", step.question(), null);
            }
            if ("TOOL".equals(step.type())) {
                runTool(run, index, step, slots);
            } else if ("SAY".equals(step.type())) {
                slots.put("__reply", Placeholders.fill(step.message(), slots));
            }
        }
        store.complete(run, steps.length, slots);
        String reply = String.valueOf(slots.getOrDefault("__reply", "Done."));
        log.info("[FLOW·ai][run={}] flow completed", run.getId());
        return new FlowResult(run.getId(), run.getIntentName(), "COMPLETED", reply, slots);
    }

    // Run a TOOL step: fill its inputs from slots, call the gate, save the output, audit it.
    private void runTool(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        Map<String, Object> inputs = resolveInputs(step.inputs(), slots);
        ToolResult result = toolExecutor.execute(step.tool(), inputs);
        recorder.recordStep(new AiStepRecord(run.getId(), index + 1, "TOOL:" + step.tool(),
                String.valueOf(inputs), String.valueOf(result.output())));
        String key = step.saveAs() != null ? step.saveAs() : step.tool();
        slots.put(key, result.output());
    }

    private Map<String, Object> resolveInputs(Map<String, String> templates, Map<String, Object> slots) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (templates != null) {
            templates.forEach((key, template) -> inputs.put(key, Placeholders.fill(template, slots)));
        }
        return inputs;
    }
}
