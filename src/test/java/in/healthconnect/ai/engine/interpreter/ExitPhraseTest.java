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
        assertThat(ExitPhrase.isExit("kya nahi kha sakta")).isFalse();   // "nahi" filler par question
        assertThat(ExitPhrase.isExit("")).isFalse();
        assertThat(ExitPhrase.isExit(null)).isFalse();
    }

    @Test
    void bareAffirmativeOrNegativeIsNotExit() {
        // Active agent me "ok"/"nahi" accept/decline hote hain - akele exit NAHI hone chahiye.
        assertThat(ExitPhrase.isExit("ok")).isFalse();
        assertThat(ExitPhrase.isExit("okay")).isFalse();
        assertThat(ExitPhrase.isExit("nahi")).isFalse();
    }
}
