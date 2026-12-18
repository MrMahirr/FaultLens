package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LocalePolicyTest {
    @Test
    void acceptsTheTwoLanguagesInAnyCase() {
        assertThat(LocalePolicy.normalize(" TR ")).isEqualTo("tr");
        assertThat(LocalePolicy.normalizeOptional("En")).isEqualTo("en");
        assertThat(LocalePolicy.normalizeOptional(" ")).isNull();
        assertThat(LocalePolicy.normalizeOptional(null)).isNull();
    }

    @Test
    void refusesEverythingElse() {
        assertThatThrownBy(() -> LocalePolicy.normalize(" ")).extracting("errorCode").isEqualTo("INVALID_LOCALE");
        assertThatThrownBy(() -> LocalePolicy.normalizeOptional("fr")).extracting("errorCode").isEqualTo("INVALID_LOCALE");
    }
}
