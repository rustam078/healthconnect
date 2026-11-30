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

    // EAGER: we always show the intent with its flow, and open-in-view is off, so a lazy proxy would fail
    // to serialize on the admin list endpoint.
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "intent_id", nullable = false)
    private AiIntent intent;

    @Column(nullable = false)
    private Integer version;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String flowDefinition;

    @Column(nullable = false)
    private Boolean active = true;
}