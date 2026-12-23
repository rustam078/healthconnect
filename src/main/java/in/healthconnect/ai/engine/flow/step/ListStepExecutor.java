package in.healthconnect.ai.engine.flow.step;

import in.healthconnect.ai.engine.flow.FlowExecutionContext;
import in.healthconnect.ai.engine.flow.FlowStepExecutor;
import in.healthconnect.ai.engine.flow.StepExecutionResult;
import in.healthconnect.ai.engine.flow.TemplateRenderer;
import in.healthconnect.ai.engine.flow.ToolExecutionPort;
import in.healthconnect.ai.intent.flow.config.DisplayConfig;
import in.healthconnect.ai.intent.flow.FlowStep;
import in.healthconnect.ai.intent.flow.StepType;
import in.healthconnect.ai.tool.dto.ToolResult;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * LIST step: ek page (jaise 5) items deterministically dikhata hai — LLM ko kuch nahi bhejta (0 token).
 * Tool se ek page laata hai, numbered list banata hai, aur "more" (agla page) + number (pick) handle karta hai.
 */
@Component
@RequiredArgsConstructor
public class ListStepExecutor implements FlowStepExecutor {

    private static final Logger log = LoggerFactory.getLogger(ListStepExecutor.class);
    private static final int DEFAULT_PAGE_SIZE = 5;
    private static final Pattern PURE_NUMBER = Pattern.compile("^\\d+$");

    private final ToolExecutionPort toolExecutionPort;

    @Override
    public StepType supportedType() {
        return StepType.LIST;
    }

    @Override
    public StepExecutionResult execute(FlowExecutionContext context, FlowStep step) {
        if (step.tool() == null || step.tool().isBlank()) {
            return StepExecutionResult.failed("Flow configuration error.", "LIST step missing tool: " + step.id());
        }
        int pageSize = (step.pageSize() != null && step.pageSize() > 0) ? step.pageSize() : DEFAULT_PAGE_SIZE;
        Paging paging = new Paging(step, currentPage(context, step), pageSize);
        String message = context.getRawUserMessage() == null ? "" : context.getRawUserMessage().trim();

        if (isMore(message)) {
            return handleMore(context, paging);
        }
        if (PURE_NUMBER.matcher(message).matches()) {
            return handlePick(context, paging, Integer.parseInt(message));
        }
        // Pehli baar aaye, ya kuch aur bola — bas current page dikha do.
        return renderCurrent(context, paging);
    }

    // LIST pagination ka chhota param-object: kaunsa step, kaunsa page, kitne items.
    private record Paging(FlowStep step, int page, int pageSize) {
        Paging atPage(int newPage) {
            return new Paging(step, newPage, pageSize);
        }
    }

    private StepExecutionResult handleMore(FlowExecutionContext context, Paging paging) {
        FlowStep step = paging.step();
        List<Map<String, Object>> nextItems = loadPage(context, paging.atPage(paging.page() + 1));
        if (nextItems == null) {
            return toolFailed(step);
        }
        if (nextItems.isEmpty()) {
            List<Map<String, Object>> current = loadPage(context, paging);
            return StepExecutionResult.waitInput(
                    "Bas, itne hi hain.\n\n" + render(step, current == null ? List.of() : current, false));
        }
        setPage(context, step, paging.page() + 1);
        return StepExecutionResult.waitInput(render(step, nextItems, nextItems.size() == paging.pageSize()));
    }

    private StepExecutionResult handlePick(FlowExecutionContext context, Paging paging, int choice) {
        FlowStep step = paging.step();
        List<Map<String, Object>> items = loadPage(context, paging);
        if (items == null) {
            return toolFailed(step);
        }
        if (choice >= 1 && choice <= items.size()) {
            applyPick(context, step, items.get(choice - 1));
            return StepExecutionResult.nextStep();
        }
        return StepExecutionResult.waitInput("Us number ka appointment nahi mila. " + render(step, items, items.size() == paging.pageSize()));
    }

    private StepExecutionResult renderCurrent(FlowExecutionContext context, Paging paging) {
        FlowStep step = paging.step();
        List<Map<String, Object>> items = loadPage(context, paging);
        if (items == null) {
            return toolFailed(step);
        }
        if (items.isEmpty() && paging.page() == 0) {
            String empty = (step.emptyMessage() != null && !step.emptyMessage().isBlank())
                    ? step.emptyMessage() : "Abhi aapke paas koi appointment nahi hai.";
            return StepExecutionResult.completed(empty);
        }
        setPage(context, step, paging.page());
        return StepExecutionResult.waitInput(render(step, items, items.size() == paging.pageSize()));
    }

    // Chuni hui item ka id (agle step ke liye) + readable label save karo, aur raw item ko is step ka output bana do.
    private void applyPick(FlowExecutionContext context, FlowStep step, Map<String, Object> item) {
        DisplayConfig display = step.display();
        Object chosenId = (display != null && display.valueKey() != null) ? item.get(display.valueKey()) : null;
        if (step.saveAs() != null && !step.saveAs().isBlank()) {
            context.getCollectedSlots().put(step.saveAs(), chosenId);
            context.putSelectionLabel(step.saveAs(), renderLine(step, item));
        }
        context.getStepOutputs().put(step.id(), item);
        log.info("[STEP:LIST] step={} picked {}={}", step.id(), step.saveAs(), chosenId);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> loadPage(FlowExecutionContext context, Paging paging) {
        FlowStep step = paging.step();
        ToolResult result = toolExecutionPort.execute(step.tool(), Map.of("page", paging.page(), "size", paging.pageSize()), false);
        context.recordToolExecution(step.tool(), result.ok(), result.message());
        if (!result.ok()) {
            return null;
        }
        Object data = result.output();
        if (step.options() != null && step.options().path() != null && !step.options().path().isBlank()) {
            data = FlowExecutionContext.navigatePath(data, step.options().path());
        }
        if (!(data instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object row : list) {
            if (row instanceof Map<?, ?> map) {
                rows.add((Map<String, Object>) map);
            }
        }
        return rows;
    }

    private String render(FlowStep step, List<Map<String, Object>> items, boolean hasMore) {
        String header = (step.message() != null && !step.message().isBlank())
                ? step.message() : "Yeh rahe aapke appointments:";
        StringBuilder sb = new StringBuilder(header);
        int number = 1;
        for (Map<String, Object> item : items) {
            sb.append("\n**").append(number++).append(".** ").append(renderLine(step, item));
        }
        sb.append("\n\nKisi appointment ka number batao details ke liye");
        sb.append(hasMore ? ", ya **more** likhein aur dekhne ke liye." : ".");
        return sb.toString();
    }

    private String renderLine(FlowStep step, Map<String, Object> item) {
        DisplayConfig display = step.display();
        if (display != null && display.template() != null && !display.template().isBlank()) {
            return TemplateRenderer.render(display.template(), item);
        }
        if (display != null && display.labelKey() != null) {
            Object label = item.get(display.labelKey());
            return label == null ? "" : String.valueOf(label);
        }
        return String.valueOf(item);
    }

    private boolean isMore(String message) {
        String lower = message.toLowerCase(Locale.ENGLISH);
        return lower.equals("aur") || lower.startsWith("aur ") || lower.contains("more") || lower.contains("next");
    }

    // Current page conversation state me yaad rehta hai (per-step key), taaki "more" agle page pe le jaaye.
    private int currentPage(FlowExecutionContext context, FlowStep step) {
        Object stored = context.getCollectedSlots().get(pageKey(step));
        return stored instanceof Number num ? num.intValue() : 0;
    }

    private void setPage(FlowExecutionContext context, FlowStep step, int page) {
        context.getCollectedSlots().put(pageKey(step), page);
    }

    private String pageKey(FlowStep step) {
        return "__list_page__" + step.id();
    }

    private StepExecutionResult toolFailed(FlowStep step) {
        return StepExecutionResult.failed(
                "Abhi aapke appointments laane me dikkat aayi. Dobara try karein.",
                "LIST tool failed: " + step.tool());
    }
}
