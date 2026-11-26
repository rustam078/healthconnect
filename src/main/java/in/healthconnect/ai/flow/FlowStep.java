package in.healthconnect.ai.flow;

import java.util.Map;

// One step of a flow (parsed from the flow JSON):
//  - ASK : ask the user for `slot`, using `question` (pauses the flow until the user replies)
//  - TOOL: run `tool` with `inputs` ({{slot}} templates), save the result into `saveAs`
//  - SAY : set the reply text from `message`
// Only the fields a given step uses are set; the rest are null.
public record FlowStep(String type, String slot, String question,
                       String tool, Map<String, String> inputs, String saveAs, String message) {
}
