package in.healthconnect.ai.flow;

import java.util.Map;

// One step of a flow (parsed from the flow JSON):
//  - ASK     : ask the user for `slot`, using `question`
//  - SUGGEST : run `optionsTool`, LLM picks the best option for the `from` slot, confirm, store its id
//  - CHOOSE  : present the list in slot `from` (labelKey/valueKey; or scalars), user picks one; store
//              its value in `slot`, its label in `labelInto`, the whole item in `pickInto` (optional)
//  - TOOL    : run `tool` with `inputs` ({{slot}} templates), save the result into `saveAs`
//  - CONFIRM : show `summary`; the user confirms (continue) or declines (cancel)
//  - SAY     : set the reply text from `message`
// Optional per-step fallback messages (keep the engine generic - no domain words in code):
//  - onEmpty  : TOOL/CHOOSE - shown when the result/options come back empty (else a generic default)
//  - onError  : TOOL - shown when the tool call fails (else onEmpty / the generic default)
//  - onCancel : CONFIRM - shown when the user declines (else a generic default)
// Only the fields a given step type uses are set; the rest are null.
public record FlowStep(String type, String slot, String question, String tool,
                       Map<String, String> inputs, String saveAs, String message,
                       String from, String optionsTool, String labelKey, String valueKey,
                       String labelInto, String pickInto, String summary, String format,
                       String onEmpty, String onError, String onCancel) {
}
