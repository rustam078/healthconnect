package in.healthconnect.ai.engine.flow;

import in.healthconnect.ai.intent.flow.value.ValueType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaFormatsTest {

    // find_doctors jaisa output: doctor objects, andar slots (time strings) + occupiedSlots.
    private static final String DOCTORS = """
            {"type":"array","items":{"type":"object","properties":{
              "doctorId":{"type":"integer"},
              "name":{"type":"string"},
              "slots":{"type":"array","items":{"type":"string","format":"time"}}
            }}}""";

    // Seedha time slots ka array (scalar).
    private static final String TIME_ARRAY = """
            {"type":"array","items":{"type":"string","format":"time"}}""";

    private static final String DATE_ARRAY = """
            {"type":"array","items":{"type":"string","format":"date"}}""";

    @Test
    void subListSlotsResolveToTime() {
        assertThat(SchemaFormats.matchType(DOCTORS, "slots")).isEqualTo(ValueType.TIME);
    }

    @Test
    void scalarTimeArrayResolvesToTime() {
        assertThat(SchemaFormats.matchType(TIME_ARRAY, null)).isEqualTo(ValueType.TIME);
    }

    @Test
    void scalarDateArrayResolvesToDate() {
        assertThat(SchemaFormats.matchType(DATE_ARRAY, null)).isEqualTo(ValueType.DATE);
    }

    @Test
    void objectOptionWithoutFormatIsNull() {
        // childrenPath nahi -> matched = doctor object, koi format nahi -> null (fuzzy/name match)
        assertThat(SchemaFormats.matchType(DOCTORS, null)).isNull();
    }

    @Test
    void missingOrBlankSchemaIsNull() {
        assertThat(SchemaFormats.matchType(null, "slots")).isNull();
        assertThat(SchemaFormats.matchType("", null)).isNull();
        assertThat(SchemaFormats.matchType("{ not json", null)).isNull();
    }

    @Test
    void unknownFormatIsNull() {
        String emailArr = "{\"type\":\"array\",\"items\":{\"type\":\"string\",\"format\":\"email\"}}";
        assertThat(SchemaFormats.matchType(emailArr, null)).isNull();
    }
}
