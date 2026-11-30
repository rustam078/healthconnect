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
                    { "type": "ASK", "slot": "date", "format": "date", "question": "Kis din? (jaise: tomorrow / kal / 2026-12-01)" },
                    { "type": "TOOL", "tool": "find_available_doctors",
                      "inputs": { "specialtyId": "{{specialtyId}}", "date": "{{date}}" }, "saveAs": "doctors",
                      "onEmpty": "{{date}} ko is specialty me koi doctor available nahi mila. Doosri date ya specialty batayein?",
                      "onError": "Doctor list laane me dikkat aa gayi, thodi der baad dobara try karein." },
                    { "type": "CHOOSE", "slot": "doctorId", "from": "doctors", "labelKey": "name", "valueKey": "doctorId",
                      "labelInto": "doctorName", "pickInto": "pickedDoctor", "question": "Kaunsa doctor? (number ya naam):" },
                    { "type": "CHOOSE", "slot": "startTime", "from": "pickedDoctor.slots",
                      "question": "Kaunsa time slot? (number ya time):" },
                    { "type": "CONFIRM",
                      "summary": "Confirm karein: Dr. {{doctorName}}, {{date}} {{startTime}}, reason: {{symptom}}. Book karu? (haan/nahi)",
                      "onCancel": "Theek hai, appointment cancel kar diya." },
                    { "type": "TOOL", "tool": "book_appointment",
                      "inputs": { "doctorId": "{{doctorId}}", "date": "{{date}}", "startTime": "{{startTime}}",
                                  "reason": "{{symptom}}", "__confirmed": "{{__confirmed}}" }, "saveAs": "booking" },
                    { "type": "SAY", "message": "Appointment book ho gaya! Dr. {{doctorName}}, {{date}} {{startTime}}." }
                  ]
                }
                """);
        booking.setEnabled(true);
        flowRepository.save(booking);
        log.info("Seeded AI flow: BOOK_APPOINTMENT");
    }
}
