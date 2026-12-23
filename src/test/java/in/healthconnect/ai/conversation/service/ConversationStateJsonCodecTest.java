package in.healthconnect.ai.conversation.service;

import in.healthconnect.ai.conversation.service.AiConversationStateService.PausedFlow;
import in.healthconnect.ai.engine.interpreter.InterpreterContext.OptionItem;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// ConversationStateJsonCodec ke read/write branches ka direct guard - khaas kar corrupt-JSON par saaf 500
// aur null/blank par safe defaults (ye hi branches service me pehle chhupe hue the).
class ConversationStateJsonCodecTest {

    private final ConversationStateJsonCodec codec =
            new ConversationStateJsonCodec(JsonMapper.builder().build());

    @Test
    void writeSerializesObjectToJson() {
        String json = codec.write(Map.of("doctorId", 12));
        assertThat(json).contains("doctorId").contains("12");
    }

    @Test
    void readMapReturnsEmptyForNullOrBlank() {
        assertThat(codec.readMap(null)).isEmpty();
        assertThat(codec.readMap("   ")).isEmpty();
    }

    @Test
    void readMapParsesValidJsonAsUnmodifiable() {
        Map<String, Object> parsed = codec.readMap("{\"a\":1,\"b\":\"x\"}");
        assertThat(parsed).containsEntry("a", 1).containsEntry("b", "x");
        assertThatThrownBy(() -> parsed.put("c", 2)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void readMapThrows500OnCorruptedJson() {
        assertThatThrownBy(() -> codec.readMap("{not valid json"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(500));
    }

    @Test
    void readOptionListReturnsEmptyForNullOrBlank() {
        assertThat(codec.readOptionList(null)).isEmpty();
        assertThat(codec.readOptionList("")).isEmpty();
    }

    @Test
    void readOptionListParsesValidJson() {
        List<OptionItem> options = codec.readOptionList("[{\"id\":\"3\",\"label\":\"Neurology\"}]");
        assertThat(options).hasSize(1);
        assertThat(options.getFirst().id()).isEqualTo("3");
        assertThat(options.getFirst().label()).isEqualTo("Neurology");
    }

    @Test
    void readOptionListThrows500OnCorruptedJson() {
        assertThatThrownBy(() -> codec.readOptionList("[{bad"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void readOptionReturnsNullForNullOrBlank() {
        assertThat(codec.readOption(null)).isNull();
        assertThat(codec.readOption("  ")).isNull();
    }

    @Test
    void readOptionParsesValidJson() {
        OptionItem option = codec.readOption("{\"id\":\"5\",\"label\":\"Cardiology\"}");
        assertThat(option).isNotNull();
        assertThat(option.id()).isEqualTo("5");
    }

    @Test
    void readOptionThrows500OnCorruptedJson() {
        assertThatThrownBy(() -> codec.readOption("{bad"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void readTypedParsesPausedFlowRoundTrip() {
        PausedFlow original = new PausedFlow(
                "BOOK_APPOINTMENT", 7, "select_time", null, null, null, null, null, null, true, null);
        String json = codec.write(original);
        PausedFlow back = codec.read(json, PausedFlow.class, "paused flow");
        assertThat(back.activeIntent()).isEqualTo("BOOK_APPOINTMENT");
        assertThat(back.flowId()).isEqualTo(7);
        assertThat(back.confirmationPending()).isTrue();
    }

    @Test
    void readTypedThrowsLabelledMessageOnCorruptedJson() {
        assertThatThrownBy(() -> codec.read("{bad", PausedFlow.class, "paused flow"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getReason()).contains("paused flow"));
    }
}
