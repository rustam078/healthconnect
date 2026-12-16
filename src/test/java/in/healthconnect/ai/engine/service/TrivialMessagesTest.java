package in.healthconnect.ai.engine.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TrivialMessagesTest {

    @Test
    void pureGreetingsAreDetected() {
        assertThat(TrivialMessages.isGreeting("Hi")).isTrue();
        assertThat(TrivialMessages.isGreeting("hello")).isTrue();
        assertThat(TrivialMessages.isGreeting("Hello there")).isTrue();
        assertThat(TrivialMessages.isGreeting("good morning")).isTrue();
        assertThat(TrivialMessages.isGreeting("Hi!!!")).isTrue();
    }

    @Test
    void messagesWithRealContentAreNotGreetings() {
        // "hi" ke saath asli symptom - ye interpreter ke paas jaana chahiye, greeting nahi.
        assertThat(TrivialMessages.isGreeting("Hi mera sar dard kar raha hai")).isFalse();
        assertThat(TrivialMessages.isGreeting("book appointment")).isFalse();
        assertThat(TrivialMessages.isGreeting("hey can you help me book")).isFalse();
    }

    @Test
    void emptyOrPunctuationOnlyIsNotGreeting() {
        assertThat(TrivialMessages.isGreeting("")).isFalse();
        assertThat(TrivialMessages.isGreeting("   ")).isFalse();
        assertThat(TrivialMessages.isGreeting("???")).isFalse();
        assertThat(TrivialMessages.isGreeting(null)).isFalse();
    }
}
