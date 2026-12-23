package in.healthconnect.ai.engine.interpreter;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ExitPhraseTest {

    @Test
    void shortAllExitWordsAreExit() {
        assertThat(ExitPhrase.isExit("bas")).isTrue();
        assertThat(ExitPhrase.isExit("done thanks")).isTrue();
        assertThat(ExitPhrase.isExit("ok bye")).isTrue();
    }

    @Test
    void realQuestionsAreNotExit() {
        assertThat(ExitPhrase.isExit("ye medicine kaise leni hai")).isFalse();
        assertThat(ExitPhrase.isExit("kya nahi kha sakta")).isFalse();   // "nahi" exit-word par question
        assertThat(ExitPhrase.isExit("")).isFalse();
        assertThat(ExitPhrase.isExit(null)).isFalse();
    }
}
