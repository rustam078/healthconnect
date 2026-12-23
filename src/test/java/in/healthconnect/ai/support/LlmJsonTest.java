package in.healthconnect.ai.support;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LlmJsonTest {

    @Test
    void plainObjectPassesThrough() {
        assertThat(LlmJson.extractObject("{\"a\":1}")).isEqualTo("{\"a\":1}");
    }

    @Test
    void stripsCodeFences() {
        assertThat(LlmJson.extractObject("```json\n{\"a\":1}\n```")).isEqualTo("{\"a\":1}");
        assertThat(LlmJson.extractObject("```\n{\"a\":1}\n```")).isEqualTo("{\"a\":1}");
    }

    @Test
    void extractsObjectFromSurroundingProse() {
        assertThat(LlmJson.extractObject("Sure, here: {\"tool\":\"x\"} thanks")).isEqualTo("{\"tool\":\"x\"}");
    }

    @Test
    void nullOrNoObjectIsSafe() {
        assertThat(LlmJson.extractObject(null)).isEqualTo("");
        assertThat(LlmJson.extractObject("no json here")).isEqualTo("no json here");
    }
}
