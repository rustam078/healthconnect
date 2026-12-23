package in.healthconnect.ai.engine.service;

import in.healthconnect.ai.conversation.dto.TokenUsage;
import in.healthconnect.ai.conversation.entity.AiConversation;
import in.healthconnect.ai.conversation.entity.AiConversationMessage;
import in.healthconnect.ai.conversation.entity.MessageRole;
import in.healthconnect.ai.conversation.service.ConversationStore;
import in.healthconnect.ai.engine.dto.AgentReply;
import in.healthconnect.ai.engine.dto.AgentScope;
import in.healthconnect.ai.engine.dto.ChatTurn;
import in.healthconnect.ai.engine.dto.LlmResponse;
import in.healthconnect.ai.engine.prompt.AiPrompts;
import in.healthconnect.ai.tool.dto.ToolResult;
import in.healthconnect.ai.tool.entity.AiTool;
import in.healthconnect.ai.tool.executor.ToolExecutor;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import in.healthconnect.portal.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// AI-ONLY agent (experiment): the LLM drives the whole conversation. Each turn we feed it the system
// prompt (with the tool catalog) + recent history; it either calls a tool (plain JSON) or replies to the
// user. We run the tool, feed the result back, and loop - up to MAX_STEPS. Every LLM call's tokens are
// summed so we can see what one turn costs. Heavy logging shows exactly what the model decided.
@Service
@RequiredArgsConstructor
public class AiAgentService {

    private static final Logger log = LoggerFactory.getLogger(AiAgentService.class);
    private static final int MAX_STEPS = 5;        // tool calls allowed per user message (loop guard)
    private static final int HISTORY_WINDOW = 10;  // recent turns given to the LLM as context

    private final LlmService llmService;
    private final ConversationStore store;
    private final ToolExecutor toolExecutor;
    private final AiToolRepository toolRepository;
    private final ObjectMapper objectMapper;
    private final CurrentUserProvider currentUser;

    // Standalone entry (conversation khud open/add karta). Saare enabled tools ke saath.
    public AgentReply handle(String sessionId, String userMessage) {
        String userRef = String.valueOf(currentUser.currentUser().getId());   // owns the conversation
        AiConversation conv = store.openOrStart(sessionId, userRef);
        List<ChatTurn> context = toTurns(store.recentHistory(conv.getId(), HISTORY_WINDOW));
        if (conv.getName() == null || conv.getName().isBlank()) {
            store.nameIfAbsent(conv.getId(), titleFor(userMessage));   // AI names a new session (once)
        }
        store.addUser(conv.getId(), userMessage);
        return runTurn(conv, context, userMessage, new AgentScope(AiPrompts.BOOKING_AGENT_INSTRUCTIONS, null, null));
    }

    // Agent turn chalaao jab conversation pehle se open hai aur user message add ho chuka hai (caller ne kiya).
    // history = is message se PEHLE ki turns. scope = is intent ka instruction + scoped tools.
    public AgentReply runTurn(AiConversation conv, List<ChatTurn> history, String userMessage, AgentScope scope) {
        log.info("[AGENT] conv={} USER: {} tools={}", conv.getSessionId(), userMessage, scope.allowedTools());
        String system = buildSystemPrompt(scope);
        int[] totals = {0, 0, 0};   // prompt, completion, total - summed across every LLM call this turn
        String input = userMessage;
        List<ChatTurn> context = new ArrayList<>(history);

        for (int step = 0; step < MAX_STEPS; step++) {
            LlmResponse llm = llmService.complete(system, context, input);
            add(totals, llm.usage());
            log.info("[AGENT] conv={} step={} tokens(p/c/t)={}/{}/{} LLM: {}", conv.getSessionId(), step, totals[0], totals[1], totals[2], llm.reply());

            // Agent ne dusre intent pe handoff maanga -> koi visible reply save nahi, caller us flow pe le jaata.
            String handoff = parseHandoff(llm.reply());
            if (handoff != null) {
                log.info("[AGENT] conv={} HANDOFF -> {}", conv.getSessionId(), handoff);
                return AgentReply.builder()
                        .sessionId(conv.getSessionId()).handoffIntent(handoff)
                        .promptTokens(totals[0]).completionTokens(totals[1]).totalTokens(totals[2])
                        .build();
            }

            ToolCall call = parseToolCall(llm.reply());
            if (call == null) {
                return finish(conv, llm.reply(), totals);
            }
            context.add(new ChatTurn(MessageRole.USER, input));
            context.add(new ChatTurn(MessageRole.ASSISTANT, llm.reply()));
            String result = runTool(conv, call);
            input = formatToolResult(call.tool, result);
        }
        return finish(conv, "Sorry, I couldn't complete that. Could you try again?", totals);
    }

    // Run one tool the LLM asked for and return its result as JSON text (also saved to the transcript).
    private String runTool(AiConversation conv, ToolCall call) {
        Map<String, Object> args = new HashMap<>(call.args == null ? Map.of() : call.args);
        args.put("__confirmed", "true");   // experiment: let writes run; the model confirms via the prompt
        log.info("[AGENT] conv={} TOOL-CALL {} args={}", conv.getSessionId(), call.tool, call.args);
        ToolResult result = toolExecutor.execute(call.tool, args);
        log.info("[AGENT] conv={} TOOL-RESULT {} ok={} msg={}", conv.getSessionId(), call.tool, result.ok(), result.message());
        if (result.ok() && isWriteTool(call.tool)) {
            store.setStatus(conv.getId(), "COMPLETED", null);   // a write succeeded (e.g. appointment booked)
        }
        String json = toJson(result);
        store.addTool(conv.getId(), call.tool, json);
        return json;
    }

    // A write tool is one that needs confirmation (e.g. book_appointment) - its success completes the chat.
    private boolean isWriteTool(String toolName) {
        return toolRepository.findByNameAndEnabledTrue(toolName).map(AiTool::isConfirmRequired).orElse(false);
    }

    // A short, meaningful title for a new chat (one small LLM call); falls back to the raw first message.
    private String titleFor(String firstMessage) {
        try {
            String title = llmService.complete(AiPrompts.CHAT_TITLE, List.of(), firstMessage).reply();
            if (title != null && !title.isBlank()) {
                return title.strip().replaceAll("^[\"']|[\"']$", "");
            }
        } catch (Exception e) {
            log.warn("[AGENT] title generation failed: {}", e.getMessage());
        }
        return firstMessage;
    }

    // Final assistant reply ko turn ke total tokens ke saath save karo aur client ko return karo.
    private AgentReply finish(AiConversation conv, String reply, int[] tokens) {
        store.addAssistant(conv.getId(), reply, new TokenUsage(tokens[0], tokens[1], tokens[2]));
        log.info("[AGENT] conv={} DONE tokens(p/c/t)={}/{}/{}", conv.getSessionId(), tokens[0], tokens[1], tokens[2]);
        return AgentReply.builder()
                .sessionId(conv.getSessionId()).reply(reply)
                .promptTokens(tokens[0]).completionTokens(tokens[1]).totalTokens(tokens[2])
                .build();
    }

    // Scope ke tools se catalog banao (null/empty = saare enabled) aur intent-specific instructions inject karo.
    private String buildSystemPrompt(AgentScope scope) {
        List<String> allowedTools = scope.allowedTools();
        List<AiTool> tools = toolRepository.findByEnabledTrue();
        if (allowedTools != null && !allowedTools.isEmpty()) {
            tools = tools.stream().filter(t -> allowedTools.contains(t.getName())).toList();
        }
        String instructions = (scope.instructions() == null || scope.instructions().isBlank())
                ? AiPrompts.BOOKING_AGENT_INSTRUCTIONS : scope.instructions();
        String handoffIntents = (scope.handoffIntents() == null || scope.handoffIntents().isBlank())
                ? "(none - never hand off; handle everything yourself or say it's out of scope)"
                : scope.handoffIntents();
        return AiPrompts.AGENT_SYSTEM
                .replace("{today}", java.time.LocalDate.now().toString())
                .replace("{instructions}", instructions)
                .replace("{handoffIntents}", handoffIntents)
                .replace("{tools}", toolCatalog(tools));
    }

    // Reply {"handoff":"INTENT"} ho to us intent ka naam lauta do; warna null.
    private String parseHandoff(String reply) {
        if (reply == null) {
            return null;
        }
        String json = stripFences(reply).trim();
        if (!json.startsWith("{") || !json.contains("handoff")) {
            return null;
        }
        int lastBrace = json.lastIndexOf('}');
        if (lastBrace > 0) {
            json = json.substring(0, lastBrace + 1);
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            JsonNode handoff = node.get("handoff");
            return (handoff != null && handoff.isString() && !handoff.asString().isBlank())
                    ? handoff.asString().trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    // One line per tool: name, description, and its input fields (* = required) - from the tool's schema.
    private String toolCatalog(List<AiTool> tools) {
        StringBuilder sb = new StringBuilder();

        int index = 1;
        for (AiTool tool : tools) {
            sb.append(index++).append(". ").append(tool.getName())
                    .append("\n   Description: ")
                    .append(tool.getDescription() == null ? "" : tool.getDescription())
                    .append("\n   Inputs: ")
                    .append(inputFields(tool.getInputSchema()))
                    .append("\n   Output: ")
                    .append(outputFields(tool.getOutputSchema()))
                    .append("\n\n");
        }

        return sb.isEmpty() ? "(no tools available)" : sb.toString();
    }
    // Read the input JSON Schema into a short "field*, field" list (required fields marked with *).
    private String inputFields(String schemaJson) {
        if (schemaJson == null || schemaJson.isBlank()) {
            return "None";
        }

        try {
            JsonNode schema = objectMapper.readTree(schemaJson);
            JsonNode props = schema.path("properties");

            List<String> required = new ArrayList<>();
            schema.path("required").forEach(n -> required.add(n.asString()));

            List<String> fields = new ArrayList<>();

            props.propertyNames().forEach(name -> {
                JsonNode field = props.path(name);

                StringBuilder item = new StringBuilder(name)
                        .append(": ")
                        .append(field.path("type").asString("unknown"));

                if (field.hasNonNull("format")) {
                    item.append(", format=").append(field.path("format").asString());
                }

                if (required.contains(name)) {
                    item.append(" (required)");
                }

                fields.add(item.toString());
            });

            return fields.isEmpty() ? "None" : String.join("; ", fields);

        } catch (Exception e) {
            log.warn("[AGENT] Invalid input schema: {}", e.getMessage());
            return "Schema unavailable";
        }
    }

    private String outputFields(String schemaJson) {
        if (schemaJson == null || schemaJson.isBlank()) {
            return "Not defined";
        }

        try {
            JsonNode schema = objectMapper.readTree(schemaJson);

            String type = schema.path("type").asString("unknown");

            if ("array".equals(type)) {
                JsonNode items = schema.path("items");
                return "Array of " + objectFields(items);
            }

            if ("object".equals(type)) {
                return objectFields(schema);
            }

            return type;

        } catch (Exception e) {
            log.warn("[AGENT] Invalid output schema: {}", e.getMessage());
            return "Schema unavailable";
        }
    }

    private String objectFields(JsonNode schema) {
        JsonNode props = schema.path("properties");

        List<String> fields = new ArrayList<>();

        props.propertyNames().forEach(name -> {
            JsonNode field = props.path(name);

            String type = field.path("type").asString("unknown");

            fields.add(name + ": " + type);
        });

        return fields.isEmpty()
                ? schema.path("type").asString("object")
                : "{" + String.join(", ", fields) + "}";
    }

    // If the reply is a {"tool":...,"args":...} object, parse it; otherwise it's a normal text reply.
    private ToolCall parseToolCall(String reply) {
        if (reply == null) {
            return null;
        }
        String json = stripFences(reply).trim();
        if (!json.startsWith("{")) {
            return null;
        }
        // Trailing fence/prose (```) ko aakhri '}' tak kaat do, taaki valid tool-call JSON parse ho jaaye.
        int lastBrace = json.lastIndexOf('}');
        if (lastBrace > 0) {
            json = json.substring(0, lastBrace + 1);
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.hasNonNull("tool")) {
                return null;
            }
            Map<String, Object> args = node.has("args")
                    ? objectMapper.convertValue(node.get("args"), Map.class) : Map.of();
            return new ToolCall(node.get("tool").asString(), args);
        } catch (Exception e) {
            return null;
        }
    }

    // Strip a ```json ... ``` (or ``` ... ```) fence the model sometimes wraps JSON in.
    private String stripFences(String text) {
        String t = text.trim();
        if (t.startsWith("```")) {
            t = t.replaceFirst("(?s)^```[a-zA-Z]*\\s*", "").replaceFirst("(?s)\\s*```$", "");
        }
        return t;
    }

    private List<ChatTurn> toTurns(List<AiConversationMessage> messages) {
        List<ChatTurn> turns = new ArrayList<>();
        for (AiConversationMessage m : messages) {
            if (m.getRole() == MessageRole.USER || m.getRole() == MessageRole.ASSISTANT) {
                turns.add(new ChatTurn(m.getRole(), m.getContent()));
            }
        }
        return turns;
    }

    private void add(int[] totals, TokenUsage usage) {
        totals[0] += usage.prompt() == null ? 0 : usage.prompt();
        totals[1] += usage.completion() == null ? 0 : usage.completion();
        totals[2] += usage.total() == null ? 0 : usage.total();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    // The LLM's parsed tool request.
    private record ToolCall(String tool, Map<String, Object> args) {
    }

    private String formatToolResult(String toolName, String resultJson) {
        return """
            <TOOL_RESULT>
            Tool: %s
            Data: %s
            </TOOL_RESULT>
            """.formatted(toolName, resultJson);
    }
}
