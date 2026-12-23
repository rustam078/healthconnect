package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.OptionMatcher;
import in.healthconnect.ai.engine.flow.OptionMatcher.MatchResult;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.TemplateRenderer;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.prompt.ResponseLimits;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.config.DisplayConfig;
import in.healthconnect.ai.intent.flow.value.DataReference;
import in.healthconnect.ai.intent.flow.config.FilterConfig;
import in.healthconnect.ai.intent.flow.value.ValueSource;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.config.OptionSource;
import in.healthconnect.ai.intent.flow.config.OptionsConfig;
import in.healthconnect.ai.intent.flow.config.SelectMode;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.intent.flow.value.ValueType;
import in.healthconnect.ai.engine.flow.SchemaFormats;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Executes {@link StepType#SELECT} steps in both {@link SelectMode#CHOOSE} and {@link SelectMode#SUGGEST} modes.
 * Options come from {@link OptionSource#STEP_OUTPUT} (a prior TOOL step's saved output) or
 * {@link OptionSource#CONSTANT} (an inline list), with filters and {@code childrenPath} support.
 */
@Component
@RequiredArgsConstructor
public class SelectStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(SelectStepExecutor.class);
    private final LlmService llmService;
    private final OptionMatcher optionMatcher;
    private final AiToolRepository toolRepository;

    @Override
    public StepType supportedType() {
        return StepType.SELECT;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        if (step.saveAs() == null || step.saveAs().isBlank()) {
            return StepExecutionResult.failed("Flow configuration error.", "SELECT step missing saveAs: " + step.id());
        }

        InterpretationResult interp = context.getInterpretation();
        if (interp != null) {
            if (interp.action() == InterpretationAction.SELECT_OPTION) {
                context.consumeTurnInterpretation();
                return handleOptionSelection(context, step, interp.optionId());
            }
            if (interp.action() == InterpretationAction.ACCEPT_SUGGESTION) {
                context.consumeTurnInterpretation();
                return handleAcceptSuggestion(context, step);
            }
            if (interp.action() == InterpretationAction.REJECT_SUGGESTION) {
                context.consumeTurnInterpretation();
                return handleRejectSuggestion(context, step);
            }
        }

        List<OptionItem> options = loadOptions(context, step);
        if (options == null) {
            return StepExecutionResult.failed(
                    "Unable to load options right now.",
                    "Failed loading options for SELECT step: " + step.id()
            );
        }
        if (options.isEmpty()) {
            return handleEmptyOptions(context, step);
        }

        context.setAvailableOptions(options);

        if (interp != null && interp.action() == InterpretationAction.ASK_QUESTION) {
            context.consumeTurnInterpretation();
            return answerQuestion(context, step, options);
        }

        StepExecutionResult fromHint = tryResolveHint(context, step, options);
        if (fromHint != null) {
            return fromHint;
        }

        StepExecutionResult kept = tryKeepExistingValue(context, step, options);
        if (kept != null) {
            return kept;
        }

        if (step.mode() == SelectMode.SUGGEST && !context.isSuggestionRejectedForTurn()) {
            OptionItem suggested = recommendOption(context, step, options);
            if (suggested != null) {
                context.setPendingSuggestion(suggested);
                log.info("[STEP:SELECT] step={} mode=SUGGEST options={} suggestedId={}",
                        step.id(), options.size(), suggested.id());
                return StepExecutionResult.waitInput(
                        "Based on your details, I suggest **" + suggested.label()
                                + "**. Would you like to go with this, or choose a different option?"
                );
            }
        }

        context.setPendingSuggestion(null);
        log.info("[STEP:SELECT] step={} mode=CHOOSE options={}", step.id(), options.size());
        String note = context.getAvailabilityNote();
        String lead = (note != null && !note.isBlank()) ? "These are available at " + note + ". " : "";
        return StepExecutionResult.waitInput(lead + formatChoosePrompt(step, options));
    }

    // Use an up-front hint for this slot: auto-pick an exact match, narrow an ambiguous one, or re-ask
    // when the named value is not available. Returns null when there is no usable hint (fall back to normal).
    private StepExecutionResult tryResolveHint(FlowExecutionContext context, FlowStep step, List<OptionItem> options) {
        Object raw = context.peekHint(step.saveAs());
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        String hintValue = String.valueOf(raw).trim();
        MatchResult match = optionMatcher.match(hintValue, options, matchType(context, step));
        return switch (match.outcome()) {
            case EXACT -> {
                applySelection(context, step, match.option());
                noteExplicitVsRecommended(context, step, options, match.option());
                log.info("[STEP:SELECT] step={} hint='{}' resolved to {}", step.id(), hintValue, match.option().id());
                yield StepExecutionResult.nextStep();
            }
            case AMBIGUOUS -> {
                context.consumeHint(step.saveAs());
                context.setAvailableOptions(match.candidates());
                yield StepExecutionResult.waitInput(
                        "I found a few matches for \"" + hintValue + "\". " + formatChoosePrompt(step, match.candidates()));
            }
            // NONE: stated value abhi available nahi -> hint KEEP karo (consume nahi), taaki baad me koi
            // change (e.g. doctor) use available bana de to honour ho sake. (LLM-pick sirf explicit reply pe.)
            case NONE -> {
                String note = context.getAvailabilityNote();
                String lead = (note != null && !note.isBlank())
                        ? "\"" + hintValue + "\" is not available at " + note + ". "
                        : "\"" + hintValue + "\" isn't available" + contextLabel(context, step) + ". ";
                yield StepExecutionResult.waitInput(lead + formatChoosePrompt(step, options));
            }
        };
    }

    // On a re-run (e.g. after an earlier choice changed), keep a previously chosen value if it is still
    // among the current options; otherwise drop the now-stale value so the step asks again. Returns null
    // when there is nothing to keep (first visit) or the value was dropped — both fall through to the ask.
    private StepExecutionResult tryKeepExistingValue(FlowExecutionContext context, FlowStep step, List<OptionItem> options) {
        Object existing = context.getCollectedSlots().get(step.saveAs());
        if (existing == null) {
            return null;
        }
        MatchResult match = optionMatcher.match(String.valueOf(existing), options, matchType(context, step));
        if (match.outcome() == MatchResult.Outcome.EXACT) {
            applySelection(context, step, match.option());
            log.info("[STEP:SELECT] step={} kept {}={} (still available)", step.id(), step.saveAs(), existing);
            return StepExecutionResult.nextStep();
        }
        context.getCollectedSlots().remove(step.saveAs());
        context.getCollectedSlots().remove(FlowExecutionContext.SELECTION_LABEL_PREFIX + step.saveAs());
        log.info("[STEP:SELECT] step={} dropped stale {}={} (no longer available)", step.id(), step.saveAs(), existing);
        return null;
    }

    // " with <name>" when this step's options are filtered by an earlier choice (e.g. a doctor), for a
    // clearer message like "11am isn't available with Dr. Rustam Ali"; empty when there is no such context.
    private String contextLabel(FlowExecutionContext context, FlowStep step) {
        FilterConfig filter = step.filter();
        if (filter == null || filter.getEquals() == null) {
            return "";
        }
        DataReference ref = filter.getEquals();
        if (ref.source() != ValueSource.SLOT || ref.key() == null) {
            return "";
        }
        Object label = context.getCollectedSlots().get(FlowExecutionContext.SELECTION_LABEL_PREFIX + ref.key());
        return label == null ? "" : " with " + label;
    }

    private StepExecutionResult handleOptionSelection(FlowExecutionContext context, FlowStep step, String optionId) {
        List<OptionItem> options = context.getAvailableOptions();
        OptionItem matched = options.stream()
                .filter(o -> o.id() != null && o.id().equals(optionId))
                .findFirst()
                .orElse(null);
        if (matched == null) {
            // The reply was not an exact id (e.g. "2pm" for a "14:00:00" slot) — resolve it the same
            // robust way a hint is resolved, so time formats and spelling are tolerated deterministically.
            MatchResult resolved = optionMatcher.match(optionId, options, matchType(context, step));
            if (resolved.outcome() == MatchResult.Outcome.EXACT) {
                matched = resolved.option();
            }
        }
        if (matched == null) {
            matched = llmPickOption(context, step, options, optionId); // deterministic fail -> LLM list me se chune
        }
        if (matched == null) {
            return StepExecutionResult.waitInput("That option is not in the current list. " + formatChoosePrompt(step, options));
        }
        applySelection(context, step, matched);
        return StepExecutionResult.nextStep();
    }

    // Deterministic match fail hone par last resort: LLM ko user text + numbered options dekar best match
    // chunwao. LLM sirf ek NUMBER lautata hai -> index validate karke option; NONE/invalid -> null (list dikhegi).
    // Sirf failure pe chalta (common formats deterministic hi resolve hote), capped, aur invent nahi kar sakta.
    private OptionItem llmPickOption(FlowExecutionContext context, FlowStep step, List<OptionItem> options, String userText) {
        if (llmService == null || options.isEmpty() || userText == null || userText.isBlank()) {
            return null;
        }
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < options.size(); i++) {
            list.append(i + 1).append(". ").append(options.get(i).label()).append("\n");
        }
        String prompt = AiPrompts.PICK_FROM_OPTIONS
                .replace("{message}", userText).replace("{options}", list.toString().strip());
        LlmResponse resp = llmService.complete(prompt, List.of(), userText, ResponseLimits.OPTION_PICK_TOKENS);
        if (resp == null) {
            return null;
        }
        context.addTokenUsage(resp.usage());
        int index = firstNumber(resp.reply()) - 1;
        if (index < 0 || index >= options.size()) {
            return null;
        }
        log.info("[STEP:SELECT] step={} llm-picked #{} = {}", step.id(), index + 1, options.get(index).id());
        return options.get(index);
    }

    // Reply me se pehla number nikaalo ("11"/"option 11" -> 11; "NONE" -> 0). 4+ digit ko invalid maano.
    private static int firstNumber(String reply) {
        if (reply == null) {
            return 0;
        }
        StringBuilder digits = new StringBuilder();
        for (char c : reply.toCharArray()) {
            if (Character.isDigit(c) && digits.length() < 4) {
                digits.append(c);
            } else if (digits.length() > 0) {
                break;
            }
        }
        return digits.isEmpty() ? 0 : Integer.parseInt(digits.toString());
    }

    private StepExecutionResult handleAcceptSuggestion(FlowExecutionContext context, FlowStep step) {
        OptionItem pending = context.getPendingSuggestion();
        if (pending == null || pending.id() == null) {
            return StepExecutionResult.waitInput("There is no pending suggestion to accept.");
        }
        applySelection(context, step, pending);
        return StepExecutionResult.nextStep();
    }

    private StepExecutionResult handleRejectSuggestion(FlowExecutionContext context, FlowStep step) {
        context.setPendingSuggestion(null);
        context.setSuggestionRejectedForTurn(true);
        List<OptionItem> options = context.getAvailableOptions();
        if (options == null || options.isEmpty()) {
            options = loadOptions(context, step);
            if (options == null || options.isEmpty()) {
                return StepExecutionResult.failed("No alternative options are available.", "Empty alternatives on reject");
            }
            context.setAvailableOptions(options);
        }
        return StepExecutionResult.waitInput("No problem. " + formatChoosePrompt(step, options));
    }

    private void applySelection(FlowExecutionContext context, FlowStep step, OptionItem chosen) {
        context.setSelectedOption(chosen);
        context.setPendingSuggestion(null);
        context.setAvailableOptions(List.of());
        context.setSuggestionRejectedForTurn(false);
        Object typed = parseTypedValue(chosen.id(), step);
        context.getCollectedSlots().put(step.saveAs(), typed);
        context.putSelectionLabel(step.saveAs(), chosen.label());
        context.consumeHint(step.saveAs());
        log.info("[STEP:SELECT] step={} saved {}={} (label={})", step.id(), step.saveAs(), typed, chosen.label());
    }

    private Object parseTypedValue(String id, FlowStep step) {
        if (id == null) {
            return null;
        }
        // Preserve integer IDs when display.valueKey is configured for entity identifiers.
        if (step.display() != null && step.display().valueKey() != null && id.matches("^[1-9]\\d*$|^0$")) {
            try {
                return Integer.parseInt(id);
            } catch (NumberFormatException ignored) {
                return id;
            }
        }
        return id;
    }

    private List<OptionItem> loadOptions(FlowExecutionContext context, FlowStep step) {
        OptionsConfig cfg = step.options();
        if (cfg == null || cfg.source() == null) {
            return null;
        }

        if (cfg.source() == OptionSource.CONSTANT) {
            return constantOptions(cfg.values());
        }

        // STEP_OUTPUT: pehle chale TOOL step ka saved output padho (dobara tool call nahi).
        Object rawData = context.resolveStepOutput(cfg.step(), cfg.path());

        if (!(rawData instanceof List<?> list)) {
            return List.of();
        }

        List<?> filtered = applyFilter(context, list, step.filter());
        List<?> available = applyAvailabilityFilter(context, filtered, step);
        List<?> items = applyChildrenPath(available, step.childrenPath());
        return toOptionItems(items, step.display(), step.infoFields());
    }

    // When the user already stated a value for a child-selected slot (e.g. a time), and each of this
    // step's options carries that slot's choices as a child list, keep only the options that actually
    // offer the stated value (e.g. only doctors free at 11am). Falls back to the full list when none match.
    private List<?> applyAvailabilityFilter(FlowExecutionContext context, List<?> list, FlowStep step) {
        // The user named a specific option for THIS step (e.g. a doctor) — honour it rather than filtering
        // it away by a child preference (e.g. a time). They can still change it after seeing its options.
        if (context.peekHint(step.saveAs()) != null) {
            return list;
        }
        FlowStep childStep = findAvailabilitySource(context, step);
        if (childStep == null) {
            return list;
        }
        String hint = String.valueOf(context.peekHint(childStep.saveAs())).trim();
        List<Object> matching = new ArrayList<>();
        for (Object item : list) {
            Object childRaw = FlowExecutionContext.navigatePath(item, childStep.childrenPath());
            if (childRaw instanceof List<?> childList
                    && optionMatcher.match(hint, toOptionItems(childList, null, null), matchType(context, childStep))
                    .outcome() == MatchResult.Outcome.EXACT) {
                matching.add(item);
            }
        }
        if (matching.isEmpty()) {
            return list;
        }
        context.setAvailabilityNote(hint);
        log.info("[STEP:SELECT] step={} filtered options by {}='{}' -> {} match",
                step.id(), childStep.saveAs(), hint, matching.size());
        return matching;
    }

    // A later SELECT step that draws its choices from THIS step's options as a child list and has a pending
    // hint — e.g. select_time (childrenPath "slots", saveAs "startTime") constrains select_doctor.
    private FlowStep findAvailabilitySource(FlowExecutionContext context, FlowStep step) {
        if (context.getFlowDefinition() == null || context.getFlowDefinition().steps() == null) {
            return null;
        }
        for (FlowStep s : context.getFlowDefinition().steps()) {
            if (s.type() == StepType.SELECT
                    && !s.id().equals(step.id())
                    && s.childrenPath() != null && !s.childrenPath().isBlank()
                    && s.saveAs() != null
                    && context.peekHint(s.saveAs()) != null
                    && sameOptionSource(s.options(), step.options())) {
                return s;
            }
        }
        return null;
    }

    private boolean sameOptionSource(OptionsConfig a, OptionsConfig b) {
        if (a == null || b == null || a.source() != b.source()) {
            return false;
        }
        return Objects.equals(a.step(), b.step()) && Objects.equals(a.path(), b.path());
    }

    private List<?> applyFilter(FlowExecutionContext context, List<?> list, FilterConfig filter) {
        if (filter == null || filter.getField() == null || filter.getField().isBlank() || filter.getEquals() == null) {
            return list;
        }
        Object expected = context.resolveDataReference(filter.getEquals());
        if (expected == null) {
            return List.of();
        }
        List<Object> out = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Object actual = map.get(filter.getField());
                if (actual != null && valuesMatch(actual, expected)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    private boolean valuesMatch(Object actual, Object expected) {
        if (Objects.equals(actual, expected)) {
            return true;
        }
        return String.valueOf(actual).equals(String.valueOf(expected));
    }

    private List<?> applyChildrenPath(List<?> items, String childrenPath) {
        if (childrenPath == null || childrenPath.isBlank()) {
            return items;
        }
        List<Object> flattened = new ArrayList<>();
        for (Object item : items) {
            Object child = FlowExecutionContext.navigatePath(item, childrenPath);
            if (child instanceof List<?> childList) {
                flattened.addAll(childList);
            } else if (child != null) {
                flattened.add(child);
            }
        }
        return flattened;
    }

    // SELECT ki match-type: pehle producer tool ke OUTPUT schema se derive karo (time/date "format") -
    // ility-ai jaisa single-source-of-truth. Schema me format na ho to step ka manual valueType (back-compat).
    private ValueType matchType(FlowExecutionContext context, FlowStep step) {
        OptionsConfig opts = step.options();
        if (opts != null && opts.step() != null && !opts.step().isBlank()) {
            FlowStep producer = context.findStep(opts.step());
            if (producer != null && producer.tool() != null && !producer.tool().isBlank()) {
                String schema = toolRepository.findByNameAndEnabledTrue(producer.tool())
                        .map(AiTool::getOutputSchema).orElse(null);
                ValueType derived = SchemaFormats.matchType(schema, step.childrenPath());
                if (derived != null) {
                    return derived;
                }
            }
        }
        return step.valueType();
    }

    private List<OptionItem> toOptionItems(List<?> items, DisplayConfig display, List<String> infoFields) {
        List<OptionItem> options = new ArrayList<>();
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            if (item instanceof Map<?, ?> map && display != null) {
                Object val = display.valueKey() == null ? null : map.get(display.valueKey());
                String label = optionLabel(display, map, val);
                if (val != null && label != null && !label.isBlank()) {
                    Object nameRaw = display.labelKey() == null ? null : map.get(display.labelKey());
                    String matchText = nameRaw != null ? String.valueOf(nameRaw) : label;
                    options.add(new OptionItem(String.valueOf(val), label, extractInfo(map, infoFields), matchText));
                }
            } else {
                String text = String.valueOf(item).trim();
                if (!text.isEmpty()) {
                    options.add(new OptionItem(text, text));
                }
            }
        }
        return options;
    }

    // No options available: show the step's emptyMessage (or a default) and, if onEmptyGoTo is set, jump
    // back to that step (e.g. re-ask the date) so the user can retry; otherwise end the flow.
    private StepExecutionResult handleEmptyOptions(FlowExecutionContext context, FlowStep step) {
        String message = (step.emptyMessage() != null && !step.emptyMessage().isBlank())
                ? step.emptyMessage()
                : "Sorry, nothing is available for that choice right now — this often happens on weekends or fully-booked days.";
        if (step.onEmptyGoTo() == null || step.onEmptyGoTo().isBlank()) {
            return StepExecutionResult.failed(message, "Empty options for SELECT step: " + step.id());
        }
        FlowStep target = context.findStep(step.onEmptyGoTo());
        if (target == null) {
            return StepExecutionResult.failed(message, "onEmptyGoTo target not found: " + step.onEmptyGoTo());
        }
        String prompt = (target.prompt() != null && !target.prompt().isBlank()) ? " " + target.prompt() : "";
        return StepExecutionResult.goTo(step.onEmptyGoTo(), message + prompt);
    }

    // Build options from an inline CONSTANT list (each value is both the id and the label).
    private List<OptionItem> constantOptions(List<String> values) {
        if (values == null) {
            return List.of();
        }
        List<OptionItem> out = new ArrayList<>();
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                String text = value.trim();
                out.add(new OptionItem(text, text));
            }
        }
        return out;
    }

    // The shown text for an option: a {field} template when configured, else the labelKey value (else the id).
    private String optionLabel(DisplayConfig display, Map<?, ?> row, Object val) {
        if (display.template() != null && !display.template().isBlank()) {
            return TemplateRenderer.render(display.template(), row);
        }
        Object lbl = display.labelKey() == null ? val : row.get(display.labelKey());
        return lbl == null ? null : String.valueOf(lbl);
    }

    // Project the configured infoFields out of a raw option row (empty when none configured or present).
    private Map<String, Object> extractInfo(Map<?, ?> row, List<String> infoFields) {
        if (infoFields == null || infoFields.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> info = new LinkedHashMap<>();
        for (String field : infoFields) {
            Object val = row.get(field);
            if (val != null) {
                info.put(field, val);
            }
        }
        return info;
    }

    private OptionItem recommendOption(FlowExecutionContext context, FlowStep step, List<OptionItem> options) {
        String hint = buildHint(context, step);
        if (hint.isBlank()) {
            return null;
        }
        OptionItem keywordMatch = matchByKeywords(step, options, hint);
        if (keywordMatch != null) {
            return keywordMatch;
        }
        if (llmService == null) {
            return null;
        }
        String optionNames = options.stream()
                .map(OptionItem::label)
                .collect(Collectors.joining("\n"));

        String prompt = AiPrompts.SUGGEST_OPTION
                .replace("{hint}", hint)
                .replace("{options}", optionNames);

        try {
            LlmResponse resp = llmService.complete(prompt, List.of(), hint, ResponseLimits.OPTION_PICK_TOKENS);
            if (resp == null) {
                return null;
            }
            context.addTokenUsage(resp.usage());
            if (resp.reply() == null || resp.reply().isBlank()) {
                return null;
            }
            String reply = resp.reply().trim();
            return options.stream()
                    .filter(o -> o.label().equalsIgnoreCase(reply))
                    .findFirst()
                    .orElseGet(() -> options.stream()
                            .filter(o -> reply.toLowerCase().contains(o.label().toLowerCase()))
                            .findFirst()
                            .orElse(null));
        } catch (Exception e) {
            return null;
        }
    }

    // Patient ne explicit specialty bola (hint EXACT) par symptom keyword kisi AUR specialty ko imply kare
    // to ek soft, non-blocking note set karo (confirm pe dikhega). Sirf deterministic keyword se - 0 LLM call.
    private void noteExplicitVsRecommended(
            FlowExecutionContext context, FlowStep step, List<OptionItem> options, OptionItem chosen) {
        if (step.mode() != SelectMode.SUGGEST || step.recommendation() == null) {
            return;
        }
        OptionItem recommended = matchByKeywords(step, options, buildHint(context, step));
        if (recommended != null && !recommended.id().equals(chosen.id())) {
            context.setAdvisoryNote("Aapke bataye lakshan ke hisaab se **" + recommended.label()
                    + "** bhi suitable ho sakta hai — agar specialty badalni ho to batayein.");
        }
    }

    // Suggestion deterministic-first: kisi option ke trigger shabd hint me mil jaayein to wahi option
    // (bina LLM ke). keywords config khaali ho to null -> upar LLM fallback chalta hai.
    private OptionItem matchByKeywords(FlowStep step, List<OptionItem> options, String hint) {
        Map<String, List<String>> keywords = step.recommendation().keywords();
        if (keywords.isEmpty()) {
            return null;
        }
        String haystack = hint.toLowerCase();
        for (OptionItem option : options) {
            List<String> triggers = keywords.get(option.label());
            if (triggers == null) {
                continue;
            }
            for (String trigger : triggers) {
                if (trigger != null && !trigger.isBlank() && haystack.contains(trigger.toLowerCase())) {
                    return option;
                }
            }
        }
        return null;
    }

    private String buildHint(FlowExecutionContext context, FlowStep step) {
        if (step.recommendation() == null || step.recommendation().basedOn() == null) {
            return "";
        }
        return step.recommendation().basedOn().stream()
                .map(k -> {
                    Object v = context.getCollectedSlots().get(k);
                    return v == null ? null : k + ": " + v;
                })
                .filter(Objects::nonNull)
                .collect(Collectors.joining(", "));
    }

    private String formatChoosePrompt(FlowStep step, List<OptionItem> options) {
        String header = (step.prompt() != null && !step.prompt().isBlank())
                ? step.prompt()
                : "Please choose one of the following options:";
        boolean hasTemplate = step.display() != null && step.display().template() != null
                && !step.display().template().isBlank();
        StringBuilder sb = new StringBuilder(header);
        char label = 'A';
        for (OptionItem option : options) {
            sb.append("\n- **").append(label++).append(".** ").append(option.label());
            if (!hasTemplate) {
                String detail = formatInfo(option.info());
                if (!detail.isEmpty()) {
                    sb.append(" — ").append(detail);
                }
            }
        }
        return sb.toString();
    }

    // Answer a question about the current options: general concepts from the model, but entity-specific facts
    // only from the option data (never invented). Then re-show the options so the patient can still choose.
    private StepExecutionResult answerQuestion(FlowExecutionContext context, FlowStep step, List<OptionItem> options) {
        String question = context.getRawUserMessage();
        String prompt = AiPrompts.ENTITY_INFO
                .replace("{options}", optionsForPrompt(options))
                .replace("{question}", question == null ? "" : question);
        String answer = "Let me know which option you'd like to choose.";
        LlmResponse resp = llmService == null ? null
                : llmService.complete(prompt, List.of(), question, ResponseLimits.GENERAL_ANSWER_TOKENS);
        if (resp != null) {
            context.addTokenUsage(resp.usage());
            if (resp.reply() != null && !resp.reply().isBlank()) {
                answer = resp.reply().trim();
            }
        }
        return StepExecutionResult.waitInput(answer + "\n\n" + formatChoosePrompt(step, options));
    }

    // Plain-text projection of the options (label + info fields) used to ground the answer prompt.
    private String optionsForPrompt(List<OptionItem> options) {
        StringBuilder sb = new StringBuilder();
        for (OptionItem o : options) {
            sb.append("- ").append(o.label());
            String detail = formatInfo(o.info());
            if (!detail.isEmpty()) {
                sb.append(" (").append(detail).append(")");
            }
            sb.append("\n");
        }
        return sb.toString().strip();
    }

    // "qualification: MBBS · experience years: 8" style subtitle from an option's info map.
    private String formatInfo(Map<String, Object> info) {
        if (info == null || info.isEmpty()) {
            return "";
        }
        return info.entrySet().stream()
                .map(e -> humanizeKey(e.getKey()) + ": " + e.getValue())
                .collect(Collectors.joining(" · "));
    }

    private String humanizeKey(String key) {
        return key.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ENGLISH);
    }
}
