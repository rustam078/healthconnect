package in.healthconnect.ai.engine.interpreter;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ResumePhraseTest {

    @Test
    void shortResumeWordsAreResume() {
        assertThat(ResumePhrase.isResume("continue")).isTrue();
        assertThat(ResumePhrase.isResume("wapas")).isTrue();
        assertThat(ResumePhrase.isResume("aage badho")).isTrue();
        assertThat(ResumePhrase.isResume("proceed")).isTrue();
    }

    @Test
    void normalMessagesAreNotResume() {
        assertThat(ResumePhrase.isResume("mere appointments dikhao")).isFalse();
        assertThat(ResumePhrase.isResume("medicine kaise leni hai")).isFalse();
        assertThat(ResumePhrase.isResume("")).isFalse();
        assertThat(ResumePhrase.isResume(null)).isFalse();
    }
}
