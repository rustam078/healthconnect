package in.healthconnect.ai.support;

import in.healthconnect.ai.flow.FlowLlm;
import in.healthconnect.ai.model.ModelGateway;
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

// Turns what a user types for a date into a real YYYY-MM-DD, so tools always get a valid date. Handles
// relative words (today/tomorrow/aaj/kal/parso), ISO dates, DD/MM/YYYY, and month-name dates like
// "29 nov", "nov 30", "29 november 2026". If it can't understand the text, it returns it unchanged.
@Service
public class DateResolver {
    private static final Logger log = LoggerFactory.getLogger(DateResolver.class);

    @Autowired
    private ModelGateway modelGateway;

    private static final DateTimeFormatter[] NUMERIC = {
            formatter("d/M/uuuu"), formatter("d-M-uuuu"),
    };
    private static final DateTimeFormatter[] WITH_YEAR = {
            formatter("d MMM uuuu"), formatter("d MMMM uuuu"), formatter("MMM d uuuu"), formatter("MMMM d uuuu"),
    };
    private static final String[] NO_YEAR = {"d MMM", "d MMMM", "MMM d", "MMMM d", "d/M", "d-M"};

    private DateResolver() {
    }

    // Strip filler words around the date: "for/on/at" before, Hindi particles "ka/ko/ke..." after.
    // So "for tomorrow", "kal ka", "27 nov ko" all reduce to the core date text.
    private static String clean(String text) {
        return text.trim().toLowerCase()
                .replaceAll("^(for|on|at|the)\\s+", "")
                .replaceAll("\\s+(ka|ke|ki|ko|pe|par|wala|wale|wali)$", "")
                .trim();
    }

    public  String resolve(String text) {
        String prompt= """
                You are a date extraction and normalization assistant.
                
                Your task is to convert any user-provided date expression into an exact calendar date in `YYYY-MM-DD` format.
                
                Rules:
                1. Understand natural-language dates such as:
                   - today, tomorrow, yesterday
                   - 1 Nov, 1 November
                   - 15th August
                   - next Monday, coming Friday
                   - 2 days from now, last week
                   - 11/01/2026
                2. Use the current date as the reference date for interpreting relative expressions.
                3. If the user does not mention a year, always assume the current year.
                4. Resolve relative dates accurately based on the current date.
                5. Return only the normalized date in `YYYY-MM-DD` format.
                6. Do not return explanations, labels, quotes, JSON, or any additional text.
                7. If the input contains no identifiable date or is genuinely ambiguous and cannot be resolved, return `INVALID`.
                
                Output examples (assuming current date is 2026-11-27):
                - Input: "today" → `2026-11-27`
                - Input: "tomorrow" → `2026-11-28`
                - Input: "yesterday" → `2026-11-26`
                - Input: "1 Nov" → `2026-11-01`
                - Input: "15 August" → `2026-08-15`
                - Input: "next Monday" → `2026-11-30`
                - Input: "2 days from now" → `2026-11-29`
                - Input: "1 December 2027" → `2027-12-01`
                
                Return the date only.
                """;
        String reply = call(prompt, text, "");
        return  reply;
    }

    // Try ISO, numeric DD/MM, then month-name formats (with and without a year); original if none match.
    private static String parseDate(String word, String original) {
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
            LocalDate date = tryParse(cleaned, defaultYear(pattern));
            if (date != null) {
                // No year given - a past date means they mean next year (bookings are in the future).
                return (date.isBefore(LocalDate.now()) ? date.plusYears(1) : date).toString();
            }
        }
        return original;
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

    // A month-name pattern with no year: default the year to the current one.
    private static DateTimeFormatter defaultYear(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
                .parseDefaulting(ChronoField.YEAR, LocalDate.now().getYear())
                .toFormatter(Locale.ENGLISH);
    }

    // One LLM call; returns the fallback on any failure.
    private String call(String system, String user, String fallback) {
        try {
            ChatClient chatClient = modelGateway.chatClient();
            String reply = chatClient.prompt().system(system).user(user).call().content();
            return reply == null ? fallback : reply;
        } catch (Exception e) {
            log.warn("[FLOW·ai][llm] call failed: {}", e.getMessage());
            return fallback;
        }
    }
}
