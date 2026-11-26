package in.healthconnect.ai.flow;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

// Seeds a starter flow the first time the app runs on an empty ai_flow table. This BOOK_APPOINTMENT
// flow is read-only for now (ask specialty + date, then list available doctors). Doctor/slot select,
// confirm and the booking write come in a later step.
@Component
@Order(4)
@RequiredArgsConstructor
public class AiFlowDataInitializer implements CommandLineRunner {

    private final Logger log = LoggerFactory.getLogger(this.getClass());
    private final AiFlowRepository flowRepository;

    @Override
    public void run(String... args) {
        if (flowRepository.count() > 0) {
            return;
        }
        AiFlow booking = new AiFlow();
        booking.setIntentName("BOOK_APPOINTMENT");
        booking.setDefinitionJson("""
                {
                  "steps": [
                    { "type": "ASK", "slot": "symptom", "question": "Aapko kya problem ya takleef hai?" },
                    { "type": "SUGGEST", "slot": "specialtyId", "from": "symptom",
                      "optionsTool": "list_specialties", "labelKey": "name", "valueKey": "id",
                      "question": "Aapki problem ke hisab se {{suggested}} theek rahega. 'haan' bolein, ya doosri specialty ka naam batayein." },
                    { "type": "ASK", "slot": "date", "question": "Kis din? (YYYY-MM-DD)" },
                    { "type": "TOOL", "tool": "find_available_doctors",
                      "inputs": { "specialtyId": "{{specialtyId}}", "date": "{{date}}" }, "saveAs": "doctors" },
                    { "type": "SAY", "message": "Available doctors mil gaye (doctors slot me). Doctor select + booking agle step me." }
                  ]
                }
                """);
        booking.setEnabled(true);
        flowRepository.save(booking);
        log.info("Seeded AI flow: BOOK_APPOINTMENT");
    }
}
