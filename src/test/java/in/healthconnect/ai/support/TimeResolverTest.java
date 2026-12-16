package in.healthconnect.ai.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TimeResolverTest {

    private final TimeResolver resolver = new TimeResolver();

    @Test
    void resolvesTwelveHourTimes() {
        assertThat(resolver.resolve("2pm")).isEqualTo("14:00");
        assertThat(resolver.resolve("2 pm")).isEqualTo("14:00");
        assertThat(resolver.resolve("2:30pm")).isEqualTo("14:30");
        assertThat(resolver.resolve("11am")).isEqualTo("11:00");
        assertThat(resolver.resolve("at 11 am")).isEqualTo("11:00");
    }

    @Test
    void resolvesTwentyFourHourTimes() {
        assertThat(resolver.resolve("14:00")).isEqualTo("14:00");
        assertThat(resolver.resolve("9:30")).isEqualTo("09:30");
        assertThat(resolver.resolve("09.30")).isEqualTo("09:30");
        assertThat(resolver.resolve("1400")).isEqualTo("14:00");
        assertThat(resolver.resolve("930")).isEqualTo("09:30");
        assertThat(resolver.resolve("14")).isEqualTo("14:00");
        assertThat(resolver.resolve("11:00:00")).isEqualTo("11:00");  // HH:mm:ss (DB slot format)
        assertThat(resolver.resolve("14:30:00")).isEqualTo("14:30");
    }

    @Test
    void handlesNoonAndMidnightEdgeCases() {
        assertThat(resolver.resolve("12pm")).isEqualTo("12:00");
        assertThat(resolver.resolve("12am")).isEqualTo("00:00");
        assertThat(resolver.resolve("noon")).isEqualTo("12:00");
        assertThat(resolver.resolve("midnight")).isEqualTo("00:00");
    }

    @Test
    void resolvesBajeEvenWhenGluedToTheHour() {
        assertThat(resolver.resolve("11 baje")).isEqualTo("11:00");
        assertThat(resolver.resolve("11baje")).isEqualTo("11:00");   // bina space ke bhi
        assertThat(resolver.resolve("9 baje")).isEqualTo("09:00");
        assertThat(resolver.resolve("11 o'clock")).isEqualTo("11:00");
    }

    @Test
    void returnsNullForAmbiguousOrInvalidWithoutModel() {
        assertThat(resolver.resolve("2")).isNull();      // 2am or 2pm — ambiguous
        assertThat(resolver.resolve("25:00")).isNull();  // out of range
        assertThat(resolver.resolve("pizza")).isNull();
        assertThat(resolver.resolve("   ")).isNull();
        assertThat(resolver.resolve(null)).isNull();
    }
}
