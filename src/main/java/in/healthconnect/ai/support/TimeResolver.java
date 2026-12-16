package in.healthconnect.ai.support;

import in.healthconnect.ai.engine.gateway.ModelGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Turns what a user types for a time into a canonical 24-hour HH:mm, so a 12-hour ("2pm") and a
// 24-hour ("14:00") value always compare the same. Deterministic parsing first; LLM only as a fallback.
@Service
public class TimeResolver {
    private static final Logger log = LoggerFactory.getLogger(TimeResolver.class);

    private final ModelGateway modelGateway;

    private static final Pattern AM_PM = Pattern.compile("^(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)$");
    private static final Pattern HOUR_MINUTE = Pattern.compile("^(\\d{1,2})[:.](\\d{2})(?:[:.]\\d{2})?$");
    private static final Pattern MILITARY = Pattern.compile("^(\\d{3,4})$");
    private static final Pattern BARE_HOUR = Pattern.compile("^(\\d{1,2})$");
    // Text me kahin bhi pehla ghanta (optional minute): "4baje sam" se "4" nikaalne ke liye.
    private static final Pattern FIRST_HOUR = Pattern.compile("(\\d{1,2})(?:[:.](\\d{2}))?");
    private static final Set<String> PM_WORDS = Set.of(
            "shaam", "sham", "saam", "sam", "evening", "eve", "raat", "night", "dopahar", "afternoon", "pm");
    private static final Set<String> AM_WORDS = Set.of("subah", "savere", "sawere", "morning", "am");

    public TimeResolver() {
        this.modelGateway = null;
    }

    @Autowired
    public TimeResolver(@Autowired(required = false) ModelGateway modelGateway) {
        this.modelGateway = modelGateway;
    }

    // Strip filler around the time: "at/around/by" before, Hindi particles "ka/ko/baje..." after.
    // Particle bina space ke bhi hat jaata hai ("11baje" -> "11"), isliye \\s* (space optional).
    private static String clean(String text) {
        return text.trim().toLowerCase(Locale.ENGLISH)
                .replace("o'clock", "").replace("oclock", "")
                .replaceAll("^(at|around|by|on|the)\\s+", "")
                .replaceAll("\\s*(ka|ke|ki|ko|pe|par|baje|bje|wala|wale|wali)$", "")
                .trim();
    }

    // Convert a user time expression into 24-hour HH:mm, or null when it cannot be resolved.
    public String resolve(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String deterministic = tryDeterministic(text);
        return deterministic != null ? deterministic : viaModel(text);
    }

    private static String tryDeterministic(String text) {
        // "baje"/"bje"/"o'clock"/"oclock" = ghanta explicit hai -> bare hour daytime ki tarah resolve hota.
        String lower = text.toLowerCase(Locale.ENGLISH);
        boolean oclock = lower.contains("baje") || lower.contains("bje")
                || lower.contains("o'clock") || lower.contains("oclock");
        String cleaned = clean(text);
        switch (cleaned) {
            case "noon", "12 noon", "midday", "dopahar" -> {
                return "12:00";
            }
            case "midnight", "12 midnight" -> {
                return "00:00";
            }
            default -> {
                return parseTime(cleaned, oclock);
            }
        }
    }

    private static String parseTime(String cleaned, boolean oclock) {
        String amPm = fromAmPm(cleaned);
        if (amPm != null) {
            return amPm;
        }
        String hourMinute = fromHourMinute(cleaned);
        if (hourMinute != null) {
            return hourMinute;
        }
        String military = fromMilitary(cleaned);
        if (military != null) {
            return military;
        }
        String hinglish = fromHinglish(cleaned);
        return hinglish != null ? hinglish : fromBareHour(cleaned, oclock);
    }

    // Hinglish meridiem + ghanta: "4baje sam"/"4 baje shaam"/"subah 9 baje"/"dopahar 2". Meridiem shabd
    // kahin bhi ho sakta hai; hour alag se nikaalte hain, phir 12h->24h. null = clear AM/PM nahi mila.
    private static String fromHinglish(String text) {
        Boolean pm = meridiemOf(text);
        if (pm == null) {
            return null;
        }
        Matcher m = FIRST_HOUR.matcher(text);
        if (!m.find()) {
            return null;
        }
        int hour = Integer.parseInt(m.group(1));
        int minute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        if (hour < 1 || hour > 12 || minute > 59) {
            return null;
        }
        if (hour == 12) {
            hour = pm ? 12 : 0;
        } else if (pm) {
            hour += 12;
        }
        return format(hour, minute);
    }

    // Shabdon me se AM/PM nikaalo (word-level, taaki "sam" kisi bade shabd ke andar galti se match na ho).
    private static Boolean meridiemOf(String text) {
        for (String word : text.toLowerCase(Locale.ENGLISH).split("[^a-z]+")) {
            if (AM_WORDS.contains(word)) {
                return Boolean.FALSE;
            }
            if (PM_WORDS.contains(word)) {
                return Boolean.TRUE;
            }
        }
        return null;
    }

    // "2pm", "2:30 pm", "12am" (-> 00:00), "12pm" (-> 12:00).
    private static String fromAmPm(String text) {
        Matcher m = AM_PM.matcher(text);
        if (!m.matches()) {
            return null;
        }
        int hour = Integer.parseInt(m.group(1));
        int minute = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
        if (hour < 1 || hour > 12 || minute > 59) {
            return null;
        }
        boolean pm = "pm".equals(m.group(3));
        if (hour == 12) {
            hour = pm ? 12 : 0;
        } else if (pm) {
            hour += 12;
        }
        return format(hour, minute);
    }

    // "14:00", "9.30".
    private static String fromHourMinute(String text) {
        Matcher m = HOUR_MINUTE.matcher(text);
        return m.matches() ? build(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))) : null;
    }

    // "1400", "930".
    private static String fromMilitary(String text) {
        Matcher m = MILITARY.matcher(text);
        if (!m.matches()) {
            return null;
        }
        int digits = Integer.parseInt(m.group(1));
        return build(digits / 100, digits % 100);
    }

    // Bare hour: 0 ya >12 hamesha 24-hour ("14" -> 14:00). 1-12 tabhi jab "baje/bje/o'clock" diya ho;
    // tab appointment-daytime assume karte hain -> 1-6 baje = PM (13-18), 7-12 = AM (12 = noon). Bina
    // "baje" ke 1-12 ambiguous (null -> LLM). Galat guess ho to SELECT slots ki list dikha deta hai.
    private static String fromBareHour(String text, boolean oclock) {
        Matcher m = BARE_HOUR.matcher(text);
        if (!m.matches()) {
            return null;
        }
        int hour = Integer.parseInt(m.group(1));
        if (hour == 0 || hour > 12) {
            return build(hour, 0);
        }
        if (!oclock) {
            return null;
        }
        return (hour >= 1 && hour <= 6) ? build(hour + 12, 0) : build(hour, 0);
    }

    private static String build(int hour, int minute) {
        return (hour > 23 || minute > 59) ? null : format(hour, minute);
    }

    private static String format(int hour, int minute) {
        return String.format("%02d:%02d", hour, minute);
    }

    private String viaModel(String text) {
        if (modelGateway == null) {
            return null;
        }
        String prompt = """
                You are a time extraction and normalization assistant.
                Convert the user-provided time expression into 24-hour HH:mm (zero-padded).
                Return ONLY HH:mm, or INVALID if it cannot be resolved.
                """;
        return fromHourMinute(call(prompt, text));
    }

    private String call(String system, String user) {
        try {
            ChatClient chatClient = modelGateway.chatClient();
            if (chatClient == null) {
                return "";
            }
            String reply = chatClient.prompt().system(system).user(user).call().content();
            return reply == null ? "" : reply.strip();
        } catch (Exception e) {
            log.warn("[FLOW·ai][llm] time resolver call failed: {}", e.getMessage());
            return "";
        }
    }
}
