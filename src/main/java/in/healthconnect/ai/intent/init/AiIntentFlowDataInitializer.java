package in.healthconnect.ai.intent.init;
import in.healthconnect.ai.intent.repository.AiIntentFlowRepository;
import in.healthconnect.ai.intent.entity.AiIntentFlow;

import in.healthconnect.ai.intent.entity.AiIntent;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

// Seeds the starter BOOK_APPOINTMENT flow in the NEW typed model (COLLECT/SELECT/TOOL/CONFIRM/RESPOND)
// into ai_intent_flows the first time that table is empty. Replaces the old flat-step seeder. The flow
// is config only - the engine (later phase) will execute it.
@Component
@Order(5)
@RequiredArgsConstructor
public class AiIntentFlowDataInitializer implements CommandLineRunner {

    private final Logger log = LoggerFactory.getLogger(this.getClass());
    private final AiIntentFlowRepository flowRepository;
    private final AiIntentRepository intentRepository;

    @Override
    public void run(String... args) {
        if (flowRepository.count() > 0) {
            return;
        }
        AiIntent intent = intentRepository.findByName("BOOK_APPOINTMENT").orElse(null);
        if (intent == null) {
            log.warn("BOOK_APPOINTMENT intent not found - skipping typed flow seed.");
            return;
        }
        AiIntentFlow flow = AiIntentFlow.builder()
                .intent(intent)
                .version(1)
                .active(true)
                .flowDefinition(BOOK_APPOINTMENT_JSON)
                .build();
        flowRepository.save(flow);
        log.info("Seeded typed intent flow: BOOK_APPOINTMENT");
    }

    // The agreed BOOK_APPOINTMENT baseline: COLLECT symptom + date, SELECT (SUGGEST specialty / CHOOSE
    // doctor + time), TOOL find_available_doctors + book_appointment (needs confirmation), CONFIRM,
    // RESPOND. select_time uses scalar options (a doctor's slots are plain time strings), so it omits
    // display - the string itself is the shown label and the saved value.
    private static final String BOOK_APPOINTMENT_JSON = """
            {
              "intent": "BOOK_APPOINTMENT",
              "name": "Book Appointment",
              "version": 1,
              "steps": [
                {
                  "id": "collect_appointment_reason",
                  "type": "COLLECT",
                  "slot": "appointmentReason",
                  "valueType": "STRING",
                  "required": true,
                  "prompt": "Please describe your health problem or the reason for your consultation.",
                  "prompts": [
                    "Please describe your health problem or the reason for your consultation.",
                    "What's bothering you? Tell me your symptoms or the reason for your visit.",
                    "Could you share what health issue you'd like to consult about?",
                    "Tell me a bit about your symptoms or why you'd like to see a doctor.",
                    "What brings you in today? Please describe your problem."
                  ]
                },
                {
                  "id": "find_specialties",
                  "type": "TOOL",
                  "tool": "list_specialties",
                  "saveAs": "specialties"
                },
                {
                  "id": "select_specialty",
                  "type": "SELECT",
                  "mode": "SUGGEST",
                  "options": {
                    "source": "STEP_OUTPUT",
                    "step": "find_specialties"
                  },
                  "recommendation": {
                    "basedOn": [
                      "appointmentReason"
                    ]
                  },
                  "display": {
                    "labelKey": "name",
                    "valueKey": "id"
                  },
                  "saveAs": "specialtyId",
                  "required": true
                },
                {
                  "id": "collect_date",
                  "type": "COLLECT",
                  "slot": "date",
                  "valueType": "DATE",
                  "required": true,
                  "prompt": "Which date would you prefer for your appointment?",
                  "prompts": [
                    "Which date would you prefer for your appointment?",
                    "What date works best for your visit?",
                    "When would you like to come in? Please pick a date.",
                    "Please choose a date for your appointment.",
                    "On which date should I book your appointment?"
                  ]
                },
                {
                  "id": "find_doctors",
                  "type": "TOOL",
                  "tool": "find_available_doctors",
                  "inputs": {
                    "specialtyId": {
                      "source": "SLOT",
                      "key": "specialtyId"
                    },
                    "date": {
                      "source": "SLOT",
                      "key": "date"
                    }
                  },
                  "saveAs": "doctors"
                },
                {
                  "id": "select_doctor",
                  "type": "SELECT",
                  "mode": "CHOOSE",
                  "options": {
                    "source": "STEP_OUTPUT",
                    "step": "find_doctors"
                  },
                  "display": {
                    "labelKey": "name",
                    "valueKey": "doctorId"
                  },
                  "infoFields": [
                    "qualification",
                    "experienceYears",
                    "consultationFee"
                  ],
                  "emptyMessage": "No doctors are available for that date.",
                  "onEmptyGoTo": "collect_date",
                  "saveAs": "doctorId",
                  "required": true
                },
                {
                  "id": "select_time",
                  "type": "SELECT",
                  "mode": "CHOOSE",
                  "options": {
                    "source": "STEP_OUTPUT",
                    "step": "find_doctors"
                  },
                  "filter": {
                    "field": "doctorId",
                    "equals": {
                      "source": "SLOT",
                      "key": "doctorId"
                    }
                  },
                  "childrenPath": "slots",
                  "valueType": "TIME",
                  "saveAs": "startTime",
                  "required": true
                },
                {
                  "id": "confirm_appointment",
                  "type": "CONFIRM",
                  "message": "Please confirm your appointment details before booking.",
                  "summary": [
                    "specialtyId",
                    "date",
                    "doctorId",
                    "startTime",
                    "appointmentReason"
                  ]
                },
                {
                  "id": "book_appointment",
                  "type": "TOOL",
                  "tool": "book_appointment",
                  "requiresConfirmation": true,
                  "inputs": {
                    "doctorId": {
                      "source": "SLOT",
                      "key": "doctorId"
                    },
                    "date": {
                      "source": "SLOT",
                      "key": "date"
                    },
                    "startTime": {
                      "source": "SLOT",
                      "key": "startTime"
                    },
                    "reason": {
                      "source": "SLOT",
                      "key": "appointmentReason"
                    }
                  },
                  "saveAs": "booking"
                },
                {
                  "id": "booking_success",
                  "type": "RESPOND",
                  "message": "Your appointment has been successfully booked."
                }
              ]
            }
            """;
}
