package in.healthconnect.ai.support;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class DateResolverTest {

    private final DateResolver resolver = new DateResolver();
    private final LocalDate ref = LocalDate.of(2026, 12, 6);

    @Test
    void resolvesRelativeAndFormattedDatesDeterministically() {
        assertThat(resolver.resolve("today", ref)).isEqualTo("2026-12-06");
        assertThat(resolver.resolve("for tomorrow", ref)).isEqualTo("2026-12-07");
        assertThat(resolver.resolve("kal ka", ref)).isEqualTo("2026-12-07");
        assertThat(resolver.resolve("2026-12-15", ref)).isEqualTo("2026-12-15");
        assertThat(resolver.resolve("20/12/2026", ref)).isEqualTo("2026-12-20");
        assertThat(resolver.resolve("25 December", ref)).isEqualTo("2026-12-25");
    }

    @Test
    void returnsNullForUnparseableDateWithoutModel() {
        assertThat(resolver.resolve("sometime next century maybe", ref)).isNull();
        assertThat(resolver.resolve("   ", ref)).isNull();
    }
}
