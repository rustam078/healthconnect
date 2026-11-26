package in.healthconnect.ai.tool;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

// Seeds the starter tools the first time the app runs on an empty ai_tool table. For now just
// find_doctors (read-only). Its handler is FindDoctorsHandler, matched by name.
@Component
@Order(3)
@RequiredArgsConstructor
public class AiToolDataInitializer implements CommandLineRunner {

    private final Logger log = LoggerFactory.getLogger(this.getClass());
    private final AiToolRepository toolRepository;

    @Override
    public void run(String... args) {
        if (toolRepository.count() > 0) {
            return;
        }
        seedListSpecialties();
        seedFindAvailableDoctors();
        log.info("Seeded {} AI tools.", toolRepository.count());
    }

    // No-payload GET: list the specialties a patient can choose from (name -> specialtyId).
    private void seedListSpecialties() {
        AiTool tool = new AiTool();
        tool.setName("list_specialties");
        tool.setDescription("List all specialties (patient can choose one)");
        tool.setHandlerType("HTTP");
        tool.setEndpoint("/api/v1/specialties");
        tool.setHttpMethod("GET");
        tool.setInputSchema("{\"required\":[],\"query\":{\"size\":\"100\"}}");
        tool.setOutputSchema("{\"resultPath\":\"data.content\"}");
        tool.setEnabled(true);
        toolRepository.save(tool);
    }

    // Patient-facing: available doctors for a specialty + date (customer-portal endpoint).
    private void seedFindAvailableDoctors() {
        AiTool tool = new AiTool();
        tool.setName("find_available_doctors");
        tool.setDescription("Available doctors for a specialty on a date");
        tool.setHandlerType("HTTP");
        tool.setEndpoint("/api/v1/customer-portal/available-doctors");
        tool.setHttpMethod("GET");
        tool.setInputSchema("{\"required\":[\"specialtyId\",\"date\"],"
                + "\"query\":{\"specialtyId\":\"{{specialtyId}}\",\"date\":\"{{date}}\"}}");
        tool.setOutputSchema("{\"resultPath\":\"data\"}");
        tool.setEnabled(true);
        toolRepository.save(tool);
    }
}
