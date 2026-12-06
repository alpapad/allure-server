package io.qameta.allure.context;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StableUidContextTest {

    private final StableUidContext context = new StableUidContext();

    @Test
    void sameKeyGivesSameUid() {
        assertThat(context.uid("abc")).isEqualTo(new StableUidContext().uid("abc"));
    }

    @Test
    void differentKeysGiveDifferentUids() {
        assertThat(context.uid("abc")).isNotEqualTo(context.uid("abd"));
    }

    @Test
    void uidHasSixteenLowerCaseHexCharacters() {
        assertThat(context.uid("abc")).matches("[0-9a-f]{16}");
        assertThat(context.uid("")).matches("[0-9a-f]{16}");
    }

    @Test
    void knownValue() {
        // first 8 bytes of SHA-256("abc"): ba7816bf8f01cfea
        assertThat(context.uid("abc")).isEqualTo("ba7816bf8f01cfea");
    }

    @Test
    void nullKeyGivesRandomUid() {
        assertThat(context.uid(null)).isNotEmpty().isNotEqualTo(context.uid(null));
        assertThat(context.isStable()).isTrue();
    }

    @Test
    void randomContextIgnoresTheKey() {
        final RandomUidContext random = new RandomUidContext();
        assertThat(random.uid("x")).isNotEqualTo(random.uid("x"));
        assertThat(random.isStable()).isFalse();
    }
}
