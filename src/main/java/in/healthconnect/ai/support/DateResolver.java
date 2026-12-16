package in.healthconnect.ai.support;

import in.healthconnect.ai.engine.gateway.ModelGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.Locale;

// Turns what a user types for a date into a real YYYY-MM-DD, so tools always get a valid date.
// Tries deterministic parsing first (today/tomorrow/yesterday/aaj/kal/parso, ISO, DD/MM/YYYY, month-name),
// and falls back to the LLM only when deterministic parsing cannot resolve a valid LocalDate.
@Service
public class DateResolver {
    private static final Logger log = LoggerFactory.getLogger(DateResolver.class);

    private final ModelGateway modelGateway;

    private static final DateTimeFormatter[] NUMERIC = {
            formatter("d/M/uuuu"), formatter("d-M-uuuu"),
    };
    private static final DateTimeFormatter[] WITH_YEAR = {
            formatter("d MMM uuuu"), formatter("d MMMM uuuu"), formatter("MMM d uuuu"), formatter("MMMM d uuuu"),
    };
    private static final String[] NO_YEAR = {"d MMM", "d MMMM", "MMM d", "MMMM d", "d/M", "d-M"};

    public DateResolver() {
        this.modelGateway = null;
    }

    @Autowired
    public DateResolver(@Autowired(required = false) ModelGateway modelGateway) {
        this.modelGateway = modelGateway;
    }

    // Strip filler words around the date: "for/on/at" before, Hindi particles "ka/ko/ke..." after.
    private static String clean(String text) {
        return text.trim().toLowerCase(Locale.ENGLISH)
                .replaceAll("^(for|on|at|the)\\s+", "")
                .replaceAll("\\s+(ka|ke|ki|ko|pe|par|wala|wale|wali)$", "")
                .trim();
    }

    public String resolve(String text) {
        return resolve(text, LocalDate.now());
    }

    public String resolve(String text, LocalDate referenceDate) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String deterministic = tryDeterministic(text, referenceDate);
        if (deterministic != null) {
            return deterministic;
        }
        if (modelGateway == null) {
            return null;
        }
        String prompt = """
                You are a date extraction and normalization assistant.
                Reference date (today): %s (YYYY-MM-DD).
                Convert the user-provided date expression into an exact calendar date in YYYY-MM-DD format.
                Return ONLY YYYY-MM-DD, or INVALID if it cannot be resolved.
                """.formatted(referenceDate);
        String reply = call(prompt, text, "");
        String trimmed = reply == null ? "" : reply.strip();
        LocalDate parsed = tryParse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE);
        return parsed == null ? null : parsed.toString();
    }

    private static String tryDeterministic(String text, LocalDate ref) {
        String cleaned = clean(text);
        switch (cleaned) {
            case "today", "aaj" -> {
                return ref.toString();
            }
            case "tomorrow", "tmrw", "kal" -> {
                return ref.plusDays(1).toString();
            }
            case "day after tomorrow", "parso" -> {
                return ref.plusDays(2).toString();
            }
            case "yesterday" -> {
                return ref.minusDays(1).toString();
            }
            default -> {
                String parsed = parseDate(cleaned, ref);
                return parsed;
            }
        }
    }

    private static String parseDate(String word, LocalDate ref) {
        String cleaned = word.replaceAll("(\\d+)(st|nd|rd|th)", "$1").replace(",", " ")
                .replaceAll("^on ", "").trim().replaceAll("\\s+", " ");
        LocalDate iso = tryParse(cleaned, DateTimeFormatter.ISO_LOCAL_DATE);
        if (iso != null) {
            return iso.toString();
        }
        for (DateTimeFormatter format : NUMERIC) {
            LocalDate date = tryParse(cleaned, format);
            if (date != null) {
                return date.toString();
            }
        }
        for (DateTimeFormatter format : WITH_YEAR) {
            LocalDate date = tryParse(cleaned, format);
            if (date != null) {
                return date.toString();
            }
        }
        for (String pattern : NO_YEAR) {
            LocalDate date = tryParse(cleaned, defaultYear(pattern, ref.getYear()));
            if (date != null) {
                return (date.isBefore(ref) ? date.plusYears(1) : date).toString();
            }
        }
        return fromBareDay(cleaned, ref);
    }

    // Sirf din number ("18") -> current month/year. Agar wo din is month me nikal chuka ho to agle
    // month ka wahi din (e.g. aaj 18 ho aur user "14" bole -> next month ki 14).
    private static String fromBareDay(String word, LocalDate ref) {
        if (!word.matches("\\d{1,2}")) {
            return null;
        }
        int day = Integer.parseInt(word);
        LocalDate candidate = atDayOrNull(ref.getYear(), ref.getMonthValue(), day);
        if (candidate == null || candidate.isBefore(ref)) {
            LocalDate nextMonth = ref.plusMonths(1);
            candidate = atDayOrNull(nextMonth.getYear(), nextMonth.getMonthValue(), day);
        }
        return candidate == null ? null : candidate.toString();
    }

    private static LocalDate atDayOrNull(int year, int month, int day) {
        try {
            return LocalDate.of(year, month, day);
        } catch (Exception ignore) {
            return null;
        }
    }

    private static LocalDate tryParse(String text, DateTimeFormatter format) {
        try {
            return LocalDate.parse(text, format);
        } catch (Exception ignore) {
            return null;
        }
    }

    private static DateTimeFormatter formatter(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .toFormatter(Locale.ENGLISH);
    }

    private static DateTimeFormatter defaultYear(String pattern, int year) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .parseDefaulting(ChronoField.YEAR, year)
                .toFormatter(Locale.ENGLISH);
    }

    private String call(String system, String user, String fallback) {
        try {
            ChatClient chatClient = modelGateway.chatClient();
            if (chatClient == null) {
                return fallback;
            }
            String reply = chatClient.prompt().system(system).user(user).call().content();
            return reply == null ? fallback : reply;
        } catch (Exception e) {
            log.warn("[FLOW·ai][llm] date resolver call failed: {}", e.getMessage());
            return fallback;
        }
    }
}
