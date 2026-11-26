package in.healthconnect.ai.flow;

import java.util.Map;

// One step of a flow (parsed from the flow JSON):
//  - ASK    : ask the user for `slot`, using `question` (pauses until the user replies)
//  - SUGGEST: run `optionsTool`, let the LLM pick the best option for the `from` slot, show it as a
//             suggestion (`question`), and on confirm store its value (valueKey) into `slot`. The user
//             deals in names (labelKey); the id (valueKey) is set behind the scenes.
//  - TOOL   : run `tool` with `inputs` ({{slot}} templates), save the result into `saveAs`
//  - SAY    : set the reply text from `message`
// Only the fields a given step type uses are set; the rest are null.
public record FlowStep(String type, String slot, String question, String tool,
                       Map<String, String> inputs, String saveAs, String message,
                       String from, String optionsTool, String labelKey, String valueKey) {
}
