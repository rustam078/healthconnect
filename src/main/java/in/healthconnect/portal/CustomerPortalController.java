package in.healthconnect.portal;

import in.healthconnect.dto.response.AppointmentResponse;
import in.healthconnect.dto.response.ConsultationResponse;
import in.healthconnect.entity.enums.AppointmentStatus;
import in.healthconnect.dto.response.SpecialtyResponse;
import in.healthconnect.report.ReportController;
import in.healthconnect.report.ReportResponse;
import in.healthconnect.wrapper.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

// The patient portal API. Guarded centrally by CUSTOMER_PORTAL_*; every call is scoped to
// the logged-in patient inside the service.
@RestController
@RequestMapping("/api/v1/customer-portal")
@RequiredArgsConstructor
public class CustomerPortalController {

    private final CustomerPortalService service;


    @GetMapping("/available-doctors")
    public ResponseEntity<ApiResponse<List<AvailableDoctorResponse>>> availableDoctors(
            @RequestParam Integer specialtyId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.success(service.availableDoctors(specialtyId, date)));
    }

    @PostMapping("/appointments")
    public ResponseEntity<ApiResponse<AppointmentResponse>> book(@RequestBody @Valid BookAppointmentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(service.book(request), "Appointment booked"));
    }

    // status optional: SCHEDULED / COMPLETED / CANCELLED / NO_SHOW. Blank/galat -> saare appointments.
    @GetMapping("/appointments")
    public ResponseEntity<ApiResponse<Page<AppointmentResponse>>> myAppointments(
            @RequestParam(required = false) String status,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(service.myAppointments(parseStatus(status), pageable)));
    }

    // Agent galat/khaali status bheje to crash na ho -> null (no filter).
    private AppointmentStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return AppointmentStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @DeleteMapping("/appointments/{id}")
    public ResponseEntity<ApiResponse<String>> cancel(@PathVariable Integer id) {
        service.cancel(id);
        return ResponseEntity.ok(ApiResponse.success("Appointment cancelled"));
    }

    // Patient-scoped consultation detail (diagnosis, medicines, tests) for one of my appointments.
    @GetMapping("/appointments/{id}/consultation")
    public ResponseEntity<ApiResponse<ConsultationResponse>> myAppointmentConsultation(@PathVariable Integer id) {
        return ResponseEntity.ok(ApiResponse.success(service.myAppointmentConsultation(id)));
    }


    @GetMapping("/reports")
    public ResponseEntity<ApiResponse<List<ReportResponse>>> myReports() {
        return ResponseEntity.ok(ApiResponse.success(service.myReports()));
    }
}
