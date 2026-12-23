package in.healthconnect.ai.tool.init;
import in.healthconnect.ai.tool.repository.AiToolRepository;
import in.healthconnect.ai.tool.entity.AiTool;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

// Seeds the starter patient-facing tools the first time the app runs on an empty ai_tool table. All
// API tools, with standard JSON Schema input and {name} url placeholders. A new tool is just a row.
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
        seedBookAppointment();
        log.info("Seeded {} AI tools.", toolRepository.count());
    }

    // GET with no inputs: list specialties (name -> id).
    private void seedListSpecialties() {
        AiTool tool = api(new ApiSeed("list_specialties", "List all specialties",
                "GET", "/api/v1/specialties?size=100", "data.content"));
        tool.setInputSchema("{\"type\":\"object\",\"properties\":{},\"required\":[]}");
        // Output = the list (after result_path). Describes the item fields so a step can pick label/value.
        tool.setOutputSchema("""
                {"type":"array","items":{"type":"object","properties":{
                  "id":{"type":"integer"},
                  "name":{"type":"string"},
                  "description":{"type":"string"}}}}""");
        toolRepository.save(tool);
    }

    // GET with query params in the url: available doctors for a specialty + date.
    private void seedFindAvailableDoctors() {
        AiTool tool = api(new ApiSeed("find_available_doctors", "Available doctors for a specialty on a date",
                "GET", "/api/v1/customer-portal/available-doctors?specialtyId={specialtyId}&date={date}", "data"));
        tool.setInputSchema("{\"type\":\"object\",\"properties\":{"
                + "\"specialtyId\":{\"type\":\"integer\"},"
                + "\"date\":{\"type\":\"string\",\"format\":\"date\"}},"
                + "\"required\":[\"specialtyId\",\"date\"]}");
        // Output = the doctor list (after result_path). Item fields a step can pick from (name, doctorId...).
        tool.setOutputSchema("""
                {"type":"array","items":{"type":"object","properties":{
                  "doctorId":{"type":"integer"},
                  "name":{"type":"string"},
                  "qualification":{"type":"string"},
                  "experienceYears":{"type":"integer"},
                  "consultationFee":{"type":"number"},
                  "slots":{"type":"array","items":{"type":"string","format":"time"}},
                  "occupiedSlots":{"type":"array","items":{"type":"string","format":"time"}}}}}""");
        toolRepository.save(tool);
    }

    // POST write tool: body = the input properties. confirm_required = runs only after CONFIRM.
    private void seedBookAppointment() {
        AiTool tool = api(new ApiSeed("book_appointment", "Book an appointment (after confirmation)",
                "POST", "/api/v1/customer-portal/appointments", "data"));
        tool.setInputSchema("{\"type\":\"object\",\"properties\":{"
                + "\"doctorId\":{\"type\":\"integer\"},\"date\":{\"type\":\"string\",\"format\":\"date\"},"
                + "\"startTime\":{\"type\":\"string\",\"format\":\"time\"},\"reason\":{\"type\":\"string\"}},"
                + "\"required\":[\"doctorId\",\"date\",\"startTime\",\"reason\"]}");
        // Output = the created appointment (after result_path). createdAt/updatedAt omitted (not useful here).
        tool.setOutputSchema("""
                {"type":"object","properties":{
                  "id":{"type":"integer"},
                  "patientId":{"type":"integer"},
                  "doctorId":{"type":"integer"},
                  "doctorName":{"type":"string"},
                  "patientName":{"type":"string"},
                  "appointmentDate":{"type":"string","format":"date"},
                  "startTime":{"type":"string","format":"time"},
                  "endTime":{"type":"string","format":"time"},
                  "durationMinutes":{"type":"integer"},
                  "status":{"type":"string"}}}""");
        tool.setConfirmRequired(true);
        toolRepository.save(tool);
    }

    // Ek API tool ka seed (naam, description, HTTP method, endpoint, result path) - param-object taaki api()
    // ek hi argument le (>4 params se bachne ke liye).
    private record ApiSeed(String name, String description, String method, String endpoint, String resultPath) {
    }

    private AiTool api(ApiSeed seed) {
        AiTool tool = new AiTool();
        tool.setName(seed.name());
        tool.setDescription(seed.description());
        tool.setType("API");
        tool.setHttpMethod(seed.method());
        tool.setEndpoint(seed.endpoint());
        tool.setResultPath(seed.resultPath());
        tool.setEnabled(true);
        return tool;
    }
}
