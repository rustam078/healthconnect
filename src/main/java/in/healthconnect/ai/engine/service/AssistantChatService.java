//package in.healthconnect.ai.engine.service;
//
//import in.healthconnect.ai.engine.prompt.AiPrompts;
//import lombok.RequiredArgsConstructor;
//import org.springframework.stereotype.Service;
//
//import java.util.List;
//
//// Plain one-shot chat (/ask): no history, no tools - just the general-chat prompt through the generic
//// LlmService. Used to quickly test that a model is wired up.
//@Service
//@RequiredArgsConstructor
//public class AssistantChatService {
//
//    private final LlmService llmService;
//
//    // Send the question to the enabled LLM and return its text reply.
//    public String ask(String question) {
//        return llmService.complete(AiPrompts.GENERAL_CHAT, List.of(), question).reply();
//    }
//}
