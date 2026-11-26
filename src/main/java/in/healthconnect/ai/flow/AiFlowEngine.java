package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.support.Placeholders;
import in.healthconnect.ai.tool.ToolExecutor;
import in.healthconnect.ai.tool.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// The generic flow engine. It walks an intent's steps (from the DB):
//  ASK     - pause for the user; take the reply as the slot value
//  SUGGEST - options tool + LLM suggest the best option, confirm, store its id behind the scenes
//  CHOOSE  - present a list the user picks from (by number or name); store value + label + item
//  TOOL    - run a tool via the gate, save its output
//  CONFIRM - show a summary; user confirms (go on) or declines (cancel) - the gate before a write
//  SAY     - set the reply
// State (slots + step) lives on the run, so a flow spans many turns. awaiting_type says how to read
// the user's next reply (ASK/SUGGEST/CHOOSE/CONFIRM).
@Service
public class AiFlowEngine {

    private static final Logger log = LoggerFactory.getLogger(AiFlowEngine.class);
    private static final Set<String> YES = Set.of("yes", "y", "haan", "ha", "han", "ok", "okay",
            "confirm", "sahi", "theek", "thik", "correct");

    private final AiFlowRepository flowRepository;
    private final FlowRunStore store;
    private final ToolExecutor toolExecutor;
    private final OptionSuggester optionSuggester;

    public AiFlowEngine(AiFlowRepository flowRepository, FlowRunStore store,
                        ToolExecutor toolExecutor, OptionSuggester optionSuggester) {
        this.flowRepository = flowRepository;
        this.store = store;
        this.toolExecutor = toolExecutor;
        this.optionSuggester = optionSuggester;
    }

    // A chosen option: what to show (label), what to store (value), and the whole item (for nesting).
    private record Choice(String label, Object value, Map<String, Object> item) {
    }

    public boolean hasFlow(String intentName) {
        return flowRepository.findByIntentNameAndEnabledTrue(intentName).isPresent();
    }

    public boolean canResume(Integer runId) {
        return runId != null && store.isAwaiting(runId);
    }

    public FlowResult start(Integer runId, String intentName) {
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(intentName).orElseThrow();
        AiFlowRun run = store.load(runId);
        store.init(run, intentName);
        log.info("[FLOW·ai][run={}] flow start intent={}", runId, intentName);
        return runSteps(run, flow);
    }

    // Continue a paused flow with the user's message, based on what we were waiting for.
    public FlowResult resume(Integer runId, String answer) {
        AiFlowRun run = store.load(runId);
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(run.getIntentName()).orElseThrow();
        Map<String, Object> slots = store.readSlots(run);
        return switch (String.valueOf(run.getAwaitingType())) {
            case "SUGGEST" -> resumeSuggest(run, flow, slots, answer);
            case "CHOOSE" -> resumeChoose(run, flow, slots, answer);
            case "CONFIRM" -> resumeConfirm(run, flow, slots, answer);
            default -> resumeAsk(run, flow, slots, answer);
        };
    }

    private FlowResult resumeAsk(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        if (run.getAwaitingSlot() != null) {
            slots.put(run.getAwaitingSlot(), answer);
            log.info("[FLOW·ai][run={}] slot {} = \"{}\"", run.getId(), run.getAwaitingSlot(), answer);
        }
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // Walk steps from the current position; pause on the first step that still needs the user.
    private FlowResult runSteps(AiFlowRun run, AiFlow flow) {
        FlowStep[] steps = store.parseSteps(flow);
        Map<String, Object> slots = store.readSlots(run);
        for (int index = run.getCurrentStep(); index < steps.length; index++) {
            FlowStep step = steps[index];
            if (isSlotStep(step) && slots.containsKey(step.slot())) {
                continue;
            }
            switch (step.type()) {
                case "ASK" -> { return pauseAsk(run, index, step, slots); }
                case "SUGGEST" -> { return pauseSuggest(run, index, step, slots); }
                case "CHOOSE" -> { return pauseChoose(run, index, step, slots); }
                case "CONFIRM" -> { return pauseConfirm(run, index, step, slots); }
                case "TOOL" -> runTool(run, index, step, slots);
                case "SAY" -> slots.put("__reply", Placeholders.fill(step.message(), slots));
                default -> log.warn("[FLOW·ai][run={}] unknown step type {}", run.getId(), step.type());
            }
        }
        store.complete(run, steps.length, slots);
        String reply = String.valueOf(slots.getOrDefault("__reply", "Done."));
        log.info("[FLOW·ai][run={}] flow completed", run.getId());
        return new FlowResult(run.getId(), run.getIntentName(), "COMPLETED", reply, slots);
    }

    private boolean isSlotStep(FlowStep step) {
        return "ASK".equals(step.type()) || "SUGGEST".equals(step.type()) || "CHOOSE".equals(step.type());
    }

    // ---- ASK ----
    private FlowResult pauseAsk(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        store.pause(run, index, step.slot(), "ASK", slots);
        return awaiting(run, step.question());
    }

    // ---- SUGGEST ----
    private FlowResult pauseSuggest(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        List<Map<String, Object>> options = runOptionsTool(run, index, step.optionsTool());
        String suggested = optionSuggester.pick(String.valueOf(slots.get(step.from())), options, step.labelKey());
        slots.put("suggested", suggested);
        storeOptionContext(slots, "__suggest", options, step);
        store.pause(run, index, step.slot(), "SUGGEST", slots);
        log.info("[FLOW·ai][run={}] suggest {} -> {}", run.getId(), step.slot(), suggested);
        return awaiting(run, Placeholders.fill(step.question(), slots));
    }

    @SuppressWarnings("unchecked")
    private FlowResult resumeSuggest(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        List<Choice> choices = normalize((List<Object>) slots.get("__suggestOptions"),
                str(slots.get("__suggestLabelKey")), str(slots.get("__suggestValueKey")));
        String picked = isYes(answer) ? String.valueOf(slots.get("suggested")) : answer;
        Choice choice = matchByLabel(choices, picked);
        if (choice == null) {
            return awaiting(run, "Ye nahi mila. In me se batayein: " + labelsText(choices));
        }
        slots.put(str(slots.get("__suggestSlot")), choice.value());
        removeKeys(slots, "__suggest", "suggested");
        return advance(run, flow, slots);
    }

    // ---- CHOOSE ----
    private FlowResult pauseChoose(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        List<Object> options = resolveList(slots, step.from());
        List<Choice> choices = normalize(options, step.labelKey(), step.valueKey());
        storeOptionContext(slots, "__choose", options, step);
        store.pause(run, index, step.slot(), "CHOOSE", slots);
        log.info("[FLOW·ai][run={}] choose {} ({} options)", run.getId(), step.slot(), choices.size());
        return awaiting(run, step.question() + "\n" + numbered(choices));
    }

    @SuppressWarnings("unchecked")
    private FlowResult resumeChoose(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        List<Choice> choices = normalize((List<Object>) slots.get("__chooseOptions"),
                str(slots.get("__chooseLabelKey")), str(slots.get("__chooseValueKey")));
        Choice choice = matchChoice(choices, answer);
        if (choice == null) {
            return awaiting(run, "Samajh nahi aaya. In me se batayein:\n" + numbered(choices));
        }
        slots.put(str(slots.get("__chooseSlot")), choice.value());
        putIfKey(slots, str(slots.get("__chooseLabelInto")), choice.label());
        putIfKey(slots, str(slots.get("__choosePickInto")), choice.item());
        removeKeys(slots, "__choose");
        return advance(run, flow, slots);
    }

    // ---- CONFIRM ----
    private FlowResult pauseConfirm(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        store.pause(run, index, "__confirm", "CONFIRM", slots);
        return awaiting(run, Placeholders.fill(step.summary(), slots));
    }

    private FlowResult resumeConfirm(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        if (!isYes(answer)) {
            store.complete(run, run.getCurrentStep() + 1, slots);
            return new FlowResult(run.getId(), run.getIntentName(), "COMPLETED", "Theek hai, booking cancel kar di.", slots);
        }
        slots.put("__confirmed", "true");
        run.setCurrentStep(run.getCurrentStep() + 1);   // past the CONFIRM step
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // ---- TOOL ----
    private void runTool(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        Map<String, Object> inputs = resolveInputs(step.inputs(), slots);
        ToolResult result = toolExecutor.execute(step.tool(), inputs);
        store.recordToolStep(run.getId(), index + 1, step.tool(), str(inputs), str(result.output()));
        slots.put(step.saveAs() != null ? step.saveAs() : step.tool(), result.output());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> runOptionsTool(AiFlowRun run, int index, String toolName) {
        ToolResult result = toolExecutor.execute(toolName, Map.of());
        store.recordToolStep(run.getId(), index + 1, toolName, "{}", str(result.output()));
        return result.output() instanceof List<?> list ? (List<Map<String, Object>>) (List<?>) list : List.of();
    }

    // ---- shared helpers ----

    // After filling a slot, clear the wait and continue walking from the same step (now skipped).
    private FlowResult advance(AiFlowRun run, AiFlow flow, Map<String, Object> slots) {
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    private FlowResult awaiting(AiFlowRun run, String reply) {
        return new FlowResult(run.getId(), run.getIntentName(), "AWAITING", reply, null);
    }

    // Turn a raw option list into choices (maps use labelKey/valueKey; scalars are their own label/value).
    @SuppressWarnings("unchecked")
    private List<Choice> normalize(List<Object> options, String labelKey, String valueKey) {
        List<Choice> choices = new ArrayList<>();
        if (options == null) {
            return choices;
        }
        for (Object option : options) {
            if (option instanceof Map<?, ?> map) {
                Object label = labelKey == null ? option : map.get(labelKey);
                Object value = valueKey == null ? option : map.get(valueKey);
                choices.add(new Choice(str(label), value, (Map<String, Object>) map));
            } else {
                choices.add(new Choice(str(option), option, null));
            }
        }
        return choices;
    }

    // Match by number (1-based) first, else by label (exact or contained).
    private Choice matchChoice(List<Choice> choices, String answer) {
        Integer number = intOrNull(answer);
        if (number != null && number >= 1 && number <= choices.size()) {
            return choices.get(number - 1);
        }
        return matchByLabel(choices, answer);
    }

    private Choice matchByLabel(List<Choice> choices, String answer) {
        if (answer == null) {
            return null;
        }
        String needle = answer.trim().toLowerCase();
        for (Choice choice : choices) {
            String label = choice.label().toLowerCase();
            if (label.equals(needle) || label.contains(needle)) {
                return choice;
            }
        }
        return null;
    }

    private String numbered(List<Choice> choices) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < choices.size(); i++) {
            out.append(i + 1).append(". ").append(choices.get(i).label()).append("\n");
        }
        return out.toString().trim();
    }

    private String labelsText(List<Choice> choices) {
        return choices.stream().map(Choice::label).reduce((a, b) -> a + ", " + b).orElse("");
    }

    // Read a list from slots by a dot path, e.g. "doctors" or "pickedDoctor.slots".
    @SuppressWarnings("unchecked")
    private List<Object> resolveList(Map<String, Object> slots, String path) {
        Object current = slots;
        for (String key : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(key);
            } else {
                return List.of();
            }
        }
        return current instanceof List<?> list ? (List<Object>) list : List.of();
    }

    // Remember an options list + its keys so resume can re-read them (prefix = __suggest / __choose).
    private void storeOptionContext(Map<String, Object> slots, String prefix, List<?> options, FlowStep step) {
        slots.put(prefix + "Options", options);
        slots.put(prefix + "Slot", step.slot());
        slots.put(prefix + "LabelKey", step.labelKey());
        slots.put(prefix + "ValueKey", step.valueKey());
        slots.put(prefix + "LabelInto", step.labelInto());
        slots.put(prefix + "PickInto", step.pickInto());
    }

    private void putIfKey(Map<String, Object> slots, String key, Object value) {
        if (key != null && !"null".equals(key)) {
            slots.put(key, value);
        }
    }

    private void removeKeys(Map<String, Object> slots, String... prefixes) {
        slots.keySet().removeIf(key -> {
            for (String prefix : prefixes) {
                if (key.equals(prefix) || key.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        });
    }

    private Map<String, Object> resolveInputs(Map<String, String> templates, Map<String, Object> slots) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (templates != null) {
            templates.forEach((key, template) -> inputs.put(key, Placeholders.fill(template, slots)));
        }
        return inputs;
    }

    private boolean isYes(String answer) {
        return answer != null && YES.contains(answer.trim().toLowerCase());
    }

    private void clearAwaiting(AiFlowRun run) {
        run.setAwaitingSlot(null);
        run.setAwaitingType(null);
    }

    private Integer intOrNull(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String str(Object value) {
        return value == null ? null : value.toString();
    }
}
