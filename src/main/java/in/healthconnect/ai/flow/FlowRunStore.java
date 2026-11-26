package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.observe.AiFlowRunRepository;
import in.healthconnect.ai.observe.AiRunRecorder;
import in.healthconnect.ai.observe.AiStepRecord;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

// Reads/writes a flow run's state (slots, current step, status), parses the flow JSON into steps, and
// audits tool steps. Kept separate so the engine stays about *flow logic*, not JDBC/JSON plumbing.
@Service
public class FlowRunStore {

    private final AiFlowRunRepository runRepository;
    private final AiRunRecorder recorder;
    private final ObjectMapper objectMapper;

    public FlowRunStore(AiFlowRunRepository runRepository, AiRunRecorder recorder, ObjectMapper objectMapper) {
        this.runRepository = runRepository;
        this.recorder = recorder;
        this.objectMapper = objectMapper;
    }

    public AiFlowRun load(Integer runId) {
        return runRepository.findById(runId).orElseThrow();
    }

    public boolean isAwaiting(Integer runId) {
        return runRepository.findById(runId).map(run -> "AWAITING".equals(run.getStatus())).orElse(false);
    }

    // Reset a run to the start of a flow.
    public void init(AiFlowRun run, String intentName) {
        run.setIntentName(intentName);
        run.setSlotsJson("{}");
        run.setCurrentStep(0);
        run.setAwaitingSlot(null);
        run.setStatus("STARTED");
        runRepository.save(run);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> readSlots(AiFlowRun run) {
        String json = run.getSlotsJson();
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        return objectMapper.readValue(json, Map.class);
    }

    public void saveSlots(AiFlowRun run, Map<String, Object> slots) {
        run.setSlotsJson(objectMapper.writeValueAsString(slots));
        runRepository.save(run);
    }

    // Pause the flow at a step, waiting for the user. awaitingType says how to read the answer:
    // ASK (take the message as the slot value) or SUGGEST (confirm/pick an option).
    public void pause(AiFlowRun run, int step, String slot, String awaitingType, Map<String, Object> slots) {
        run.setSlotsJson(objectMapper.writeValueAsString(slots));
        run.setCurrentStep(step);
        run.setAwaitingSlot(slot);
        run.setAwaitingType(awaitingType);
        run.setStatus("AWAITING");
        runRepository.save(run);
    }

    // Finish the flow.
    public void complete(AiFlowRun run, int stepCount, Map<String, Object> slots) {
        run.setSlotsJson(objectMapper.writeValueAsString(slots));
        run.setCurrentStep(stepCount);
        run.setAwaitingSlot(null);
        run.setAwaitingType(null);
        run.setStatus("COMPLETED");
        runRepository.save(run);
    }

    // Audit one tool step under this run.
    public void recordToolStep(Integer runId, int stepNo, String toolName, String input, String output) {
        recorder.recordStep(new AiStepRecord(runId, stepNo, "TOOL:" + toolName, input, output));
    }

    // Parse the flow's JSON into its ordered steps.
    public FlowStep[] parseSteps(AiFlow flow) {
        return objectMapper.treeToValue(objectMapper.readTree(flow.getDefinitionJson()).path("steps"),
                FlowStep[].class);
    }
}
