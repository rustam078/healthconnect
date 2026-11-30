package in.healthconnect.ai.intent.init;
import in.healthconnect.ai.intent.repository.AiIntentRepository;
import in.healthconnect.ai.intent.entity.AiIntent;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

// Seeds the starter intents the first time the app runs on an empty ai_intent table. GENERAL is the
// safe catch-all and must always exist. After this, intents are managed from data (later: admin UI).
@Component
@Order(2)
@RequiredArgsConstructor
public class AiIntentDataInitializer implements CommandLineRunner {

    private final Logger log = LoggerFactory.getLogger(this.getClass());
    private final AiIntentRepository intentRepository;

    @Override
    public void run(String... args) {
        if (intentRepository.count() > 0) {
            return;
        }
        save("BOOK_APPOINTMENT", "wants to book or schedule a new doctor appointment");
        save("MY_APPOINTMENTS", "asks about their existing or upcoming appointments");
        save("MY_REPORTS", "asks about their lab reports or test results");
        save("GENERAL", "general chat, a greeting, or anything not covered above");
        log.info("Seeded {} starter AI intents.", intentRepository.count());
    }

    private void save(String name, String description) {
        AiIntent intent = new AiIntent();
        intent.setName(name);
        intent.setDescription(description);
        intent.setEnabled(true);
        intentRepository.save(intent);
    }
}
