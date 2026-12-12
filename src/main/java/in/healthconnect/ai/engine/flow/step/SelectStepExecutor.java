package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.engine.interpreter.InterpretationAction;
import in.healthconnect.ai.engine.interpreter.InterpretationResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.engine.service.LlmService;
import in.healthconnect.ai.intent.flow.DisplayConfig;
import in.healthconnect.ai.intent.flow.FilterConfig;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.OptionSource;
import in.healthconnect.ai.intent.flow.OptionsConfig;
import in.healthconnect.ai.intent.flow.SelectMode;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.tool.dto.ToolResult;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Executes {@link StepType#SELECT} steps in both {@link SelectMode#CHOOSE} and {@link SelectMode#SUGGEST} modes.
 * Supports {@link OptionSource#TOOL} and {@link OptionSource#STEP_OUTPUT}, filters, and {@code childrenPath}.
 */
@Component
@RequiredArgsConstructor
public class SelectStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(SelectStepExecutor.class);
    private final ToolExecutionPort toolExecutionPort;
    private final LlmService llmService;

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
            return StepExecutionResult.failed(
                    "No available options were found for your request.",
                    "Empty options for SELECT step: " + step.id()
            );
        }

        context.setAvailableOptions(options);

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
        return StepExecutionResult.waitInput(formatChoosePrompt(step, options));
    }

    private StepExecutionResult handleOptionSelection(FlowExecutionContext context, FlowStep step, String optionId) {
        OptionItem matched = context.getAvailableOptions().stream()
                .filter(o -> o.id() != null && o.id().equals(optionId))
                .findFirst()
                .orElse(null);
        if (matched == null) {
            return StepExecutionResult.waitInput("That option is not in the current list. " + formatChoosePrompt(step, context.getAvailableOptions()));
        }
        applySelection(context, step, matched);
        return StepExecutionResult.nextStep();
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

        Object rawData;
        if (cfg.source() == OptionSource.TOOL) {
            if (cfg.tool() == null || cfg.tool().isBlank()) {
                return null;
            }
            ToolResult result = toolExecutionPort.execute(cfg.tool(), Map.of(), false);
            context.recordToolExecution(cfg.tool(), result.ok(), result.message());
            if (!result.ok()) {
                return null;
            }
            rawData = FlowExecutionContext.navigatePath(result.output(), cfg.path());
        } else {
            rawData = context.resolveStepOutput(cfg.step(), cfg.path());
        }

        if (!(rawData instanceof List<?> list)) {
            return List.of();
        }

        List<?> filtered = applyFilter(context, list, step.filter());
        List<?> items = applyChildrenPath(filtered, step.childrenPath());
        return toOptionItems(items, step.display());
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

    private List<OptionItem> toOptionItems(List<?> items, DisplayConfig display) {
        List<OptionItem> options = new ArrayList<>();
        for (Object item : items) {
            if (item == null) {
                continue;
            }
            if (item instanceof Map<?, ?> map && display != null) {
                Object val = display.valueKey() == null ? null : map.get(display.valueKey());
                Object lbl = display.labelKey() == null ? val : map.get(display.labelKey());
                if (val != null && lbl != null) {
                    options.add(new OptionItem(String.valueOf(val), String.valueOf(lbl)));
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

    private OptionItem recommendOption(FlowExecutionContext context, FlowStep step, List<OptionItem> options) {
        if (llmService == null) {
            return null;
        }
        String hint = buildHint(context, step);
        if (hint.isBlank()) {
            return null;
        }
        String optionNames = options.stream()
                .map(OptionItem::label)
                .collect(Collectors.joining("\n"));

        String prompt = AiPrompts.SUGGEST_OPTION
                .replace("{hint}", hint)
                .replace("{options}", optionNames);

        try {
            LlmResponse resp = llmService.complete(prompt, List.of(), hint);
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
        StringBuilder sb = new StringBuilder(header);
        char label = 'A';
        for (OptionItem option : options) {
            sb.append("\n- **").append(label++).append(".** ").append(option.label());
        }
        return sb.toString();
    }
}
