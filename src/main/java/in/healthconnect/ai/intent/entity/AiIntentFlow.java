package in.healthconnect.ai.intent.entity;

import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "ai_intent_flows")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiIntentFlow extends BaseEntity {

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "intent_id", nullable = false)
    private AiIntent intent;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String flowDefinition;

    @Column(nullable = false)
    private Boolean active = true;
}