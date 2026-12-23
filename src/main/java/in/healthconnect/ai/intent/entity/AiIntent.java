package in.healthconnect.ai.intent.entity;

import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;


@Entity
@Table(name = "ai_intent")
@Getter
@Setter
public class AiIntent extends BaseEntity {

    @Column(name = "name", nullable = false, unique = true, length = 50)
    private String name;          // e.g. "BOOK_APPOINTMENT"

    @Column(name = "description", nullable = false, length = 255)
    private String description;    // what the user wants in this intent

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    // Ye intent FLOW (step engine) se chale ya AGENT (LLM + tools) se. Default FLOW -> purane intents waise hi.
    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 10)
    private AgentMode mode = AgentMode.FLOW;

    // AGENT mode me is intent ke agent ko sirf ye tools milein (comma-separated tool names). FLOW me ignore.
    @Column(name = "agent_tools", length = 500)
    private String agentTools;

    // AGENT mode ka intent-specific instruction (agent ka kaam + rules). Blank ho to generic default use hota.
    @Column(name = "agent_prompt", columnDefinition = "TEXT")
    private String agentPrompt;
}
