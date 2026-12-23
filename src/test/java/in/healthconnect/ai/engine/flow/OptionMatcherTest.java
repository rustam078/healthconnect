package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.engine.flow.OptionMatcher.MatchResult;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import in.healthconnect.ai.intent.flow.value.ValueType;
import in.healthconnect.ai.support.DateResolver;
import in.healthconnect.ai.support.TimeResolver;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OptionMatcherTest {

    private final OptionMatcher matcher = new OptionMatcher(new TimeResolver(), new DateResolver());

    private final List<OptionItem> times = List.of(
            new OptionItem("14:00", "14:00"),
            new OptionItem("09:30", "09:30"),
            new OptionItem("16:00", "16:00"));

    private final List<OptionItem> specialties = List.of(
            new OptionItem("5", "Cardiology"),
            new OptionItem("3", "Neurology"),
            new OptionItem("7", "General Medicine"));

    @Test
    void matchesAgainstMatchTextNotTheDisplayLabel() {
        List<OptionItem> doctors = List.of(
                new OptionItem("1", "DR Rahul Sharma - MBBS, MD", java.util.Map.of(), "Rahul Sharma"),
                new OptionItem("2", "DR Rustam Ali - MBBS", java.util.Map.of(), "Rustam Ali"));
        MatchResult r = matcher.match("Rustam Ali", doctors, ValueType.STRING);
        assertThat(r.outcome()).isEqualTo(MatchResult.Outcome.EXACT);
        assertThat(r.option().id()).isEqualTo("2");
    }

    @Test
    void matchesTimeAcrossFormatsExactOnly() {
        assertThat(matcher.match("2pm", times, ValueType.TIME).option().id()).isEqualTo("14:00");
        assertThat(matcher.match("14:00", times, ValueType.TIME).option().id()).isEqualTo("14:00");
        // 11:00 is not offered; a one-char-near time must NOT fuzzy-match a different slot.
        assertThat(matcher.match("11am", times, ValueType.TIME).outcome()).isEqualTo(MatchResult.Outcome.NONE);
    }

    @Test
    void matchesTimeHintAgainstSecondsFormattedDbSlots() {
        List<OptionItem> slots = List.of(
                new OptionItem("11:00:00", "11:00:00"),
                new OptionItem("14:30:00", "14:30:00"));
        assertThat(matcher.match("11am", slots, ValueType.TIME).option().id()).isEqualTo("11:00:00");
        assertThat(matcher.match("2:30pm", slots, ValueType.TIME).option().id()).isEqualTo("14:30:00");
    }

    @Test
    void matchesNamesExactContainsAndSpelling() {
        assertThat(matcher.match("cardiology", specialties, ValueType.STRING).option().id()).isEqualTo("5");
        assertThat(matcher.match("Cardiology", specialties, ValueType.STRING).option().id()).isEqualTo("5");
        assertThat(matcher.match("cardio", specialties, ValueType.STRING).option().id()).isEqualTo("5");
        assertThat(matcher.match("cardilogy", specialties, ValueType.STRING).option().id()).isEqualTo("5");
    }

    @Test
    void reportsAmbiguousWhenSeveralOptionsMatch() {
        List<OptionItem> doctors = List.of(
                new OptionItem("1", "Dr. Sharma"),
                new OptionItem("2", "Dr. Sharma"));
        MatchResult result = matcher.match("dr. sharma", doctors, ValueType.STRING);
        assertThat(result.outcome()).isEqualTo(MatchResult.Outcome.AMBIGUOUS);
        assertThat(result.candidates()).hasSize(2);
    }

    @Test
    void returnsNoneForUnknownOrBlankInput() {
        assertThat(matcher.match("xyz", specialties, ValueType.STRING).outcome()).isEqualTo(MatchResult.Outcome.NONE);
        assertThat(matcher.match(null, specialties, ValueType.STRING).outcome()).isEqualTo(MatchResult.Outcome.NONE);
        assertThat(matcher.match("  ", specialties, ValueType.STRING).outcome()).isEqualTo(MatchResult.Outcome.NONE);
        assertThat(matcher.match("cardiology", List.of(), ValueType.STRING).outcome()).isEqualTo(MatchResult.Outcome.NONE);
    }
}
