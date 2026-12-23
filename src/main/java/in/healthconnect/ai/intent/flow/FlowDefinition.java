package in.healthconnect.ai.intent.flow;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

// Ek flow ka typed roop. Purane flows me "version" field hota tha - ab hata diya; ignoreUnknown se wo
// (ya koi aur extra key) parse ko nahi todta, taaki purani stored JSON bhi chalti rahe.
@JsonIgnoreProperties(ignoreUnknown = true)
public record FlowDefinition(
        String intent,
        String name,
        List<FlowStep> steps
) {
}
