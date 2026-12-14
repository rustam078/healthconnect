package in.healthconnect.portal;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;

// A doctor who has at least one open slot on the chosen date, with those slots.
public record AvailableDoctorResponse(Integer doctorId, String name, String qualification, Integer experienceYears,
                                      Integer specialityId, BigDecimal consultationFee,
                                      @JsonFormat(pattern = "HH:mm") List<LocalTime> slots,
                                      @JsonFormat(pattern = "HH:mm") List<LocalTime> occupiedSlots) {
}
