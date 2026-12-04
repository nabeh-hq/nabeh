package io.github.nabehhq.nabeh.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AskHttpRequestTest {

    @Test
    void absentSynthesisFlagStaysNullForBackwardCompatibleBehavior() {
        AskHttpRequest request = new AskHttpRequest("revenue", null, null, null, null);

        assertThat(request.toAskRequest().synthesizeAnswer()).isNull();
    }

    @Test
    void explicitSynthesisFlagsArePassedThrough() {
        assertThat(new AskHttpRequest("revenue", null, null, null, Boolean.TRUE).toAskRequest().synthesizeAnswer())
                .isTrue();
        assertThat(new AskHttpRequest("revenue", null, null, null, Boolean.FALSE).toAskRequest().synthesizeAnswer())
                .isFalse();
    }

    @Test
    void useCacheDefaultsToTrueWithoutChangingTheOldContract() {
        assertThat(new AskHttpRequest("revenue", null, null, null, null).toAskRequest().useCache()).isTrue();
    }
}
