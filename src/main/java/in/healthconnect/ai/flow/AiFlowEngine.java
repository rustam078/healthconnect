package in.healthconnect.ai.flow;

import in.healthconnect.ai.observe.AiFlowRun;
import in.healthconnect.ai.support.DateResolver;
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
    // Multi-word yes (checked with contains): "ok goahead", "yes please", "ha chalo", "go for it".
    private static final Set<String> YES_PHRASES = Set.of("yes", "haan", "okay", "sure", "go ahead",
            "goahead", "goahed", "go ahed", "go for it", "chalo", "aage badho", "age badho", "proceed",
            "theek hai", "sahi hai", "done", "lets go", "let's go");
    // Phrases meaning "you decide for me" - accept the suggestion / pick the first option.
    private static final Set<String> DEFER = Set.of("ap batao", "aap batao", "app batao", "tum batao",
            "aap hi", "ap hi", "tumhi", "you decide", "aap decide", "ap decide", "you choose",
            "koi bhi", "kuch bhi", "jo bhi", "jo theek", "jo sahi", "jo acha", "pata nahi", "nahi pata",
            "nhi pata", "kya pata", "dont know", "don't know", "dunno", "idk", "no idea", "whatever",
            "anything", "aap suggest", "ap suggest", "you suggest");

    // Generic fallbacks when a step doesn't configure its own message (keeps the engine domain-neutral).
    private static final String EMPTY_DEFAULT = "Is waqt koi option available nahi mila. Kripya kuch aur try karein.";
    private static final String CANCEL_DEFAULT = "Theek hai, cancel kar diya.";

    // At CONFIRM, a not-"haan" reply that is one of these (and not a revision) means cancel. Short words
    // are matched exactly; the rest by contains - so "number" is not read as "no".
    private static final Set<String> CANCEL_WORDS = Set.of("no", "nahi", "na", "cancel");
    private static final Set<String> CANCEL_PHRASES = Set.of("rehne do", "rehne de", "nahi chahiye",
            "nahi karni", "nahi karna", "band karo", "cancel kar", "mat karo", "never mind", "chhodo",
            "chodo", "nahi book");

    private final AiFlowRepository flowRepository;
    private final FlowRunStore store;
    private final ToolExecutor toolExecutor;
    private final FlowLlm flowLlm;
    private final DateResolver dateResolver;

    public AiFlowEngine(AiFlowRepository flowRepository, FlowRunStore store,
                        ToolExecutor toolExecutor, FlowLlm flowLlm,DateResolver dateResolver) {
        this.flowRepository = flowRepository;
        this.store = store;
        this.toolExecutor = toolExecutor;
        this.flowLlm = flowLlm;
        this.dateResolver=dateResolver;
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

    public FlowResult start(Integer runId, String intentName, String firstMessage) {
        AiFlow flow = flowRepository.findByIntentNameAndEnabledTrue(intentName).orElseThrow();
        AiFlowRun run = store.load(runId);
        store.init(run, intentName);
        FlowStep[] steps = store.parseSteps(flow);
        // Cross-run memory: if this chat already had a booking, carry over what still applies; else just
        // pre-fill from the first message.
        Map<String, String> carryable = carryableFields(steps);
        Map<String, Object> prior = store.priorSlots(run.getSessionId(), run.getId(), carryable.keySet());
        if (prior.isEmpty()) {
            preExtract(run, flow, firstMessage);
        } else {
            memoryPrefill(run, steps, firstMessage, prior, carryable);
        }
        log.info("[FLOW·ai][run={}] flow start intent={}", runId, intentName);
        return runSteps(run, flow);
    }

    // Slots we can carry from a previous booking (scalar ASK/SUGGEST slots - NOT CHOOSE doctor/time,
    // which are always re-collected). key -> its question (used in the carry-over prompt).
    private Map<String, String> carryableFields(FlowStep[] steps) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FlowStep step : steps) {
            if (FlowSlots.isSlotStep(step) && !"CHOOSE".equals(step.type()) && step.slot() != null) {
                fields.put(step.slot(), step.question() == null ? step.slot() : step.question());
            }
        }
        return fields;
    }

    // Seed a new booking with the values the LLM says carry over from the previous one (dates normalised).
    private void memoryPrefill(AiFlowRun run, FlowStep[] steps, String firstMessage,
                               Map<String, Object> prior, Map<String, String> carryable) {
        Map<String, String> kept = flowLlm.carryOver(firstMessage, prior, carryable);
        if (kept.isEmpty()) {
            return;
        }
        Map<String, Object> slots = store.readSlots(run);
        for (FlowStep step : steps) {
            String value = kept.get(step.slot());
            if (!FlowSlots.isSlotStep(step) || "CHOOSE".equals(step.type()) || value == null || value.isBlank()) {
                continue;
            }
            slots.put(step.slot(), "date".equals(step.format()) ? dateResolver.resolve(value) : value);
            markSource(slots, step.slot(), "prompt");
        }
        store.saveSlots(run, slots);
        log.info("[FLOW·ai][run={}] memory pre-fill from prior run {}", run.getId(), slots.keySet());
    }

    // Pre-fill ASK slots the user already gave in their first message, so we don't ask again. The AI
    // extracts them; a date is normalised. Best-effort - if nothing is found, the flow just asks.
    private void preExtract(AiFlowRun run, AiFlow flow, String firstMessage) {
        FlowStep[] steps = store.parseSteps(flow);
        Map<String, String> fields = new LinkedHashMap<>();
        for (FlowStep step : steps) {
            if ("ASK".equals(step.type()) && step.slot() != null) {
                fields.put(step.slot(), step.question());
            }
        }
        Map<String, String> extracted = flowLlm.extract(run.getChatLog(),firstMessage, fields);
        if (extracted.isEmpty()) {
            return;
        }
        Map<String, Object> slots = store.readSlots(run);
        for (FlowStep step : steps) {
            String value = extracted.get(step.slot());
            if ("ASK".equals(step.type()) && value != null) {
                slots.put(step.slot(), "date".equals(step.format()) ? dateResolver.resolve(value) : value);
                markSource(slots, step.slot(), "prompt");   // AI pre-filled this from the first message
            }
        }
        store.saveSlots(run, slots);
        log.info("[FLOW·ai][run={}] pre-filled {}", run.getId(), slots.keySet());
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
            slots.put(run.getAwaitingSlot(), normalize(flow, run.getCurrentStep(), answer));
            markSource(slots, run.getAwaitingSlot(), "user");   // user answered this slot
            log.info("[FLOW·ai][run={}] slot {} = \"{}\"", run.getId(), run.getAwaitingSlot(), slots.get(run.getAwaitingSlot()));
        }
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // If the step this answer fills is a date (format=date), turn "tomorrow/kal/..." into a real date.
    private String normalize(AiFlow flow, int stepIndex, String answer) {
        FlowStep[] steps = store.parseSteps(flow);
        if (stepIndex < steps.length && "date".equals(steps[stepIndex].format())) {
            return dateResolver.resolve(answer);
        }
        return answer;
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
                case "CHOOSE" -> { return pauseChoose(run, flow, index, step, slots); }
                case "CONFIRM" -> { return pauseConfirm(run, index, step, slots); }
                case "TOOL" -> runTool(run, step, slots);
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
        // AI rewords the question to sound natural; the flow's question is the fallback.
        return awaiting(run, flowLlm.phrase(step.question()));
    }

    // ---- SUGGEST ----
    private FlowResult pauseSuggest(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        List<Map<String, Object>> options = runOptionsTool(run, step.optionsTool());
        String suggested = flowLlm.pick(String.valueOf(slots.get(step.from())), options, step.labelKey());
        slots.put("suggested", suggested);
        store.pause(run, index, step.slot(), "SUGGEST", slots);
        log.info("[FLOW·ai][run={}] suggest {} -> {}", run.getId(), step.slot(), suggested);
        // AI rewords it (keeping the suggested name) so it varies and feels natural, not scripted.
        return awaiting(run, flowLlm.phrase(Placeholders.fill(step.question(), slots)));
    }

    private FlowResult resumeSuggest(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        FlowStep step = currentStep(flow, run);
        List<Choice> choices = toChoices(optionList(flow, step, run, slots), step.labelKey(), step.valueKey());
        String suggested = String.valueOf(slots.get("suggested"));
        // 1) named a real specialty?  2) "haan / ok goahead / koi bhi" = accept.  3) else let AI read it.
        Choice named = matchByLabel(choices, answer);
        Choice choice = named != null ? named
                : (isYes(answer) || isDefer(answer)) ? matchByLabel(choices, suggested)
                : matchByLabel(choices, flowLlm.choose(answer, labelsOf(choices), suggested));
        if (choice == null) {
            // Maybe they want to change an earlier detail; else a doubt - answer + show the real list.
            FlowResult revised = tryRevision(run, flow, slots, answer);
            if (revised != null) {
                return revised;
            }
            return answerDoubt(run, answer, "In me se ek chuniye: " + labelsText(choices));
        }
        slots.put(step.slot(), choice.value());
        markSource(slots, step.slot(), "user");
        removeKeys(slots, "suggested");
        return advance(run, flow, slots);
    }

    // ---- CHOOSE ----
    private FlowResult pauseChoose(AiFlowRun run, AiFlow flow, int index, FlowStep step, Map<String, Object> slots) {
        List<Choice> choices = toChoices(optionList(flow, step, run, slots), step.labelKey(), step.valueKey());
        if (choices.isEmpty()) {
            return handleEmptyOptions(run, flow, index, step, slots);
        }
        store.pause(run, index, step.slot(), "CHOOSE", slots);
        log.info("[FLOW·ai][run={}] choose {} ({} options)", run.getId(), step.slot(), choices.size());
        // AI rewords the question (like ASK/SUGGEST) so the list doesn't feel scripted; the list is verbatim.
        return awaiting(run, flowLlm.phrase(Placeholders.fill(step.question(), slots)) + "\n" + numbered(choices));
    }

    private FlowResult resumeChoose(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        FlowStep step = currentStep(flow, run);
        List<Choice> choices = toChoices(optionList(flow, step, run, slots), step.labelKey(), step.valueKey());
        Choice choice = matchChoice(choices, answer);
        // "ap batao / koi bhi" = pick the first; else let AI read the free-text reply.
        if (choice == null && isDefer(answer) && !choices.isEmpty()) {
            choice = choices.get(0);
        }
        if (choice == null) {
            choice = matchByLabel(choices, flowLlm.choose(answer, labelsOf(choices), null));
        }
        if (choice == null) {
            // Maybe they want to change an earlier detail (e.g. "no Rahul" = change doctor); else a doubt.
            FlowResult revised = tryRevision(run, flow, slots, answer);
            if (revised != null) {
                return revised;
            }
            return answerDoubt(run, answer, step.question() + "\n" + numbered(choices));
        }
        slots.put(step.slot(), choice.value());
        markSource(slots, step.slot(), "user");
        putIfKey(slots, step.labelInto(), choice.label());
        putIfKey(slots, step.pickInto(), choice.item());
        return advance(run, flow, slots);
    }

    // A CHOOSE whose options came back empty (e.g. no doctors on that date). Instead of ending, re-ask the
    // nearest upstream slot (date / doctor) with a friendly note and keep the flow alive. No upstream -> end.
    private FlowResult handleEmptyOptions(AiFlowRun run, AiFlow flow, int index, FlowStep step, Map<String, Object> slots) {
        FlowStep[] steps = store.parseSteps(flow);
        int back = FlowSlots.previousSlotStepIndex(steps, index);
        String note = flowLlm.phrase(Placeholders.fill(emptyMessage(flow, step, slots), slots));
        if (back < 0) {
            store.complete(run, index + 1, slots);
            return new FlowResult(run.getId(), run.getIntentName(), "COMPLETED", note, slots);
        }
        FlowSlots.clearFrom(steps, slots, back);
        // Re-walk from the start so an earlier still-missing slot (e.g. specialty) is never skipped.
        run.setCurrentStep(0);
        clearAwaiting(run);
        store.saveSlots(run, slots);
        log.info("[FLOW·ai][run={}] empty options at {} -> re-ask from {}", run.getId(), step.slot(), steps[back].slot());
        FlowResult result = runSteps(run, flow);
        return "AWAITING".equals(result.status())
                ? new FlowResult(result.runId(), result.intent(), "AWAITING", note + "\n\n" + result.reply(), result.data())
                : result;
    }

    // The message for an empty/failed CHOOSE: the backing tool's onError (if it failed) or onEmpty, else
    // the CHOOSE's own onEmpty, else a generic default. Author-configured per flow - no domain words here.
    private String emptyMessage(AiFlow flow, FlowStep choose, Map<String, Object> slots) {
        FlowStep toolStep = toolStepFor(flow, choose.from());
        if (toolStep != null) {
            String key = toolStep.saveAs() != null ? toolStep.saveAs() : toolStep.tool();
            String configured = hasError(slots, key) && toolStep.onError() != null
                    ? toolStep.onError() : toolStep.onEmpty();
            if (configured != null) {
                return configured;
            }
        }
        return choose.onEmpty() != null ? choose.onEmpty() : EMPTY_DEFAULT;
    }

    private boolean hasError(Map<String, Object> slots, String key) {
        return slots.get("__errors") instanceof Map<?, ?> map && map.containsKey(key);
    }

    // ---- CONFIRM ----
    private FlowResult pauseConfirm(AiFlowRun run, int index, FlowStep step, Map<String, Object> slots) {
        store.pause(run, index, "__confirm", "CONFIRM", slots);
        return awaiting(run, Placeholders.fill(step.summary(), slots));
    }

    private FlowResult resumeConfirm(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        // Quick keyword yes first (fast, free); only then ask the LLM if it's an affirmation (any phrasing).
        if (!isYes(answer) && !flowLlm.isAffirmative(answer)) {
            // Not a plain "haan": maybe a revision ("change doctor") - try that before cancelling.
            FlowResult revised = tryRevision(run, flow, slots, answer);
            if (revised != null) {
                return revised;
            }
            if (isCancel(answer)) {
                store.complete(run, run.getCurrentStep() + 1, slots);
                FlowStep confirmStep = currentStep(flow, run);
                String msg = confirmStep != null && confirmStep.onCancel() != null
                        ? Placeholders.fill(confirmStep.onCancel(), slots) : CANCEL_DEFAULT;
                return new FlowResult(run.getId(), run.getIntentName(), "COMPLETED", msg, slots);
            }
            // Neither yes, nor revision, nor cancel -> a doubt: answer it and re-ask the confirmation.
            return answerDoubt(run, answer, Placeholders.fill(currentStep(flow, run).summary(), slots));
        }
        slots.put("__confirmed", "true");
        run.setCurrentStep(run.getCurrentStep() + 1);   // past the CONFIRM step
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // ---- TOOL ----
    private void runTool(AiFlowRun run, FlowStep step, Map<String, Object> slots) {
        String key = step.saveAs() != null ? step.saveAs() : step.tool();
        // A write tool (its inputs carry __confirmed) runs ONCE: if its result is already here, skip it
        // (so a jump-back / re-walk never books twice).
        if (isWriteTool(step) && slots.get(key) != null) {
            return;
        }
        Map<String, Object> inputs = resolveInputs(step.inputs(), slots);
        ToolResult result = toolExecutor.execute(step.tool(), inputs);
        // OK -> save output + clear any prior error; FAILED -> record the error so state_context shows it.
        if (result.ok()) {
            clearToolError(slots, key);
            slots.put(key, result.output());
        } else {
            recordToolError(slots, key, result.message());
        }
        log.info("[FLOW·ai][run={}] tool {} {} (inputs={})", run.getId(), step.tool(),
                result.ok() ? "OK" : "FAILED: " + result.message(), inputs);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> runOptionsTool(AiFlowRun run, String toolName) {
        ToolResult result = toolExecutor.execute(toolName, Map.of());
        log.info("[FLOW·ai][run={}] tool {} {}", run.getId(), toolName,
                result.ok() ? "OK" : "FAILED: " + result.message());
        return result.output() instanceof List<?> list ? (List<Map<String, Object>>) (List<?>) list : List.of();
    }

    // Record/clear a tool's failure message under its output key, so the builder can show it on that step.
    @SuppressWarnings("unchecked")
    private void recordToolError(Map<String, Object> slots, String key, String message) {
        Map<String, Object> errors = slots.get("__errors") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : new LinkedHashMap<>();
        errors.put(key, message);
        slots.put("__errors", errors);
    }

    @SuppressWarnings("unchecked")
    private void clearToolError(Map<String, Object> slots, String key) {
        if (slots.get("__errors") instanceof Map<?, ?> map) {
            ((Map<String, Object>) map).remove(key);
        }
    }

    // Record how a slot got its value ("prompt" = AI pre-filled, "user" = asked) for state_context.
    @SuppressWarnings("unchecked")
    private void markSource(Map<String, Object> slots, String key, String source) {
        if (key == null) {
            return;
        }
        Map<String, Object> sources = slots.get("__sources") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : new LinkedHashMap<>();
        sources.put(key, source);
        slots.put("__sources", sources);
    }

    // ---- shared helpers ----

    // After filling a slot, clear the wait and continue walking from the same step (now skipped).
    private FlowResult advance(AiFlowRun run, AiFlow flow, Map<String, Object> slots) {
        clearAwaiting(run);
        store.saveSlots(run, slots);
        return runSteps(run, flow);
    }

    // When a reply isn't a clean answer, see if it asks to CHANGE an already-set slot. If so: set the new
    // value (when named), clear that slot's downstream, and continue from the right step. Returns null when
    // it is not a revision, so the caller falls back to its normal "didn't understand" handling.
    private FlowResult tryRevision(AiFlowRun run, AiFlow flow, Map<String, Object> slots, String answer) {
        FlowStep[] steps = store.parseSteps(flow);
        FlowLlm.Revision revision = flowLlm.detectRevision(answer, revisableSlots(steps, slots));
        if (revision == null) {
            return null;
        }
        int target = FlowSlots.indexOfStepKey(steps, revision.slot());
        if (target < 0) {
            return null;
        }
        FlowSlots.clearFrom(steps, slots, target);
        boolean set = !revision.value().isBlank() && trySetSlot(run, flow, steps, target, slots, revision.value());
        // Re-walk from the start: runSteps skips filled slots and pauses at the first STILL-missing one,
        // so changing a later slot never jumps past an earlier required one (e.g. specialty unset).
        run.setCurrentStep(0);
        clearAwaiting(run);
        store.saveSlots(run, slots);
        log.info("[FLOW·ai][run={}] REVISION {} -> \"{}\" (applied={})", run.getId(),
                revision.slot(), revision.value(), set);
        return runSteps(run, flow);
    }

    // The filled ASK/SUGGEST/CHOOSE slots the user could ask to change: "key | question | current value".
    // A CHOOSE shows its label (e.g. doctorName) so the model sees "Priya Verma", not an id.
    private List<String> revisableSlots(FlowStep[] steps, Map<String, Object> slots) {
        List<String> lines = new ArrayList<>();
        for (FlowStep step : steps) {
            if (!isSlotStep(step) || slots.get(step.slot()) == null) {
                continue;
            }
            Object current = step.labelInto() != null && slots.get(step.labelInto()) != null
                    ? slots.get(step.labelInto()) : slots.get(step.slot());
            lines.add(step.slot() + " | " + (step.question() == null ? "" : step.question()) + " | " + current);
        }
        return lines;
    }

    // Set a revised slot from the value the user named: ASK takes it (dates normalised); SUGGEST/CHOOSE
    // must match a REAL option (false = couldn't match, so re-ask that step).
    private boolean trySetSlot(AiFlowRun run, AiFlow flow, FlowStep[] steps, int index,
                               Map<String, Object> slots, String value) {
        FlowStep step = steps[index];
        if ("ASK".equals(step.type())) {
            slots.put(step.slot(), "date".equals(step.format()) ? dateResolver.resolve(value) : value);
            markSource(slots, step.slot(), "user");
            return true;
        }
        List<Choice> choices = toChoices(optionList(flow, step, run, slots), step.labelKey(), step.valueKey());
        Choice choice = matchChoice(choices, value);
        if (choice == null) {
            return false;
        }
        slots.put(step.slot(), choice.value());
        markSource(slots, step.slot(), "user");
        putIfKey(slots, step.labelInto(), choice.label());
        putIfKey(slots, step.pickInto(), choice.item());
        return true;
    }

    private FlowResult awaiting(AiFlowRun run, String reply) {
        return new FlowResult(run.getId(), run.getIntentName(), "AWAITING", reply, null);
    }

    // Turn a raw option list into choices (maps use labelKey/valueKey; scalars are their own label/value).
    @SuppressWarnings("unchecked")
    private List<Choice> toChoices(List<Object> options, String labelKey, String valueKey) {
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
        // Blank needle must NOT match: label.contains("") is always true, which would silently pick the
        // first option when the LLM returns NONE (""). So an unclear reply never auto-selects.
        if (answer == null || answer.isBlank()) {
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

    private List<String> labelsOf(List<Choice> choices) {
        return choices.stream().map(Choice::label).toList();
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

    // Build a step's option list FRESH (not from a stored copy). SUGGEST runs its options tool; CHOOSE
    // uses the slot it reads from, re-running the backing (read-only) tool when that slot is empty - so a
    // revised/cleared list is rebuilt instead of relying on a stale copy.
    private List<Object> optionList(AiFlow flow, FlowStep step, AiFlowRun run, Map<String, Object> slots) {
        if ("SUGGEST".equals(step.type())) {
            return new ArrayList<>(runOptionsTool(run, step.optionsTool()));
        }
        List<Object> stored = resolveList(slots, step.from());
        if (!stored.isEmpty()) {
            return stored;
        }
        FlowStep toolStep = toolStepFor(flow, step.from());
        return toolStep == null ? stored : runToolList(run, toolStep, slots);
    }

    // The TOOL step whose saveAs matches the first segment of `path`, or null (not tool-backed).
    private FlowStep toolStepFor(AiFlow flow, String path) {
        if (path == null) {
            return null;
        }
        String head = path.split("\\.")[0];
        for (FlowStep step : store.parseSteps(flow)) {
            String saved = step.saveAs() != null ? step.saveAs() : step.tool();
            if ("TOOL".equals(step.type()) && head.equals(saved)) {
                return step;
            }
        }
        return null;
    }

    // Re-run a read-only tool step and return its output as a list (empty when not a list).
    @SuppressWarnings("unchecked")
    private List<Object> runToolList(AiFlowRun run, FlowStep toolStep, Map<String, Object> slots) {
        Map<String, Object> inputs = resolveInputs(toolStep.inputs(), slots);
        ToolResult result = toolExecutor.execute(toolStep.tool(), inputs);
        log.info("[FLOW·ai][run={}] re-run options tool {} {}", run.getId(), toolStep.tool(),
                result.ok() ? "OK" : "FAILED: " + result.message());
        return result.output() instanceof List<?> list ? new ArrayList<>((List<Object>) list) : new ArrayList<>();
    }

    // The step the run is paused on (by current_step), or null if the index is out of range.
    private FlowStep currentStep(AiFlow flow, AiFlowRun run) {
        FlowStep[] steps = store.parseSteps(flow);
        int i = run.getCurrentStep();
        return (i >= 0 && i < steps.length) ? steps[i] : null;
    }

    // A write tool: its inputs carry the __confirmed guard (e.g. book_appointment). Used to run it once.
    private boolean isWriteTool(FlowStep step) {
        return step.inputs() != null && step.inputs().containsKey("__confirmed");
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
        if (answer == null) {
            return false;
        }
        String text = answer.trim().toLowerCase();
        if (YES.contains(text)) {
            return true;
        }
        for (String phrase : YES_PHRASES) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    // User is deferring the choice to us ("you decide / koi bhi / pata nahi"). Phrases, not bare words,
    // so "koi aur batao" (tell me another) is NOT treated as deferring.
    private boolean isDefer(String answer) {
        if (answer == null) {
            return false;
        }
        String text = answer.trim().toLowerCase();
        for (String phrase : DEFER) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    // At CONFIRM: a short "no / nahi / cancel" (exact) or a cancel phrase (contains) means stop booking.
    private boolean isCancel(String answer) {
        if (answer == null) {
            return false;
        }
        String text = answer.trim().toLowerCase();
        if (CANCEL_WORDS.contains(text)) {
            return true;
        }
        for (String phrase : CANCEL_PHRASES) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    // A mid-flow doubt (not an answer / revision / cancel): give a short answer, then re-ask - the flow
    // stays paused at the same step (we don't touch current_step / awaiting), so the next reply continues.
    private FlowResult answerDoubt(AiFlowRun run, String question, String reask) {
        String doubt = flowLlm.answer(question);
        String reply = doubt.isBlank() ? reask : doubt + "\n\n" + reask;
        return awaiting(run, reply);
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
