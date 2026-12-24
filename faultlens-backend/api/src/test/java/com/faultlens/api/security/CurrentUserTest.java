package com.faultlens.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class CurrentUserTest {
    private static final CurrentUser USER = new CurrentUser(42L, "ali");

    @Test
    void requiresCurrentUserPrincipal() {
        assertThat(CurrentUser.require(USER)).isSameAs(USER);
    }

    @Test
    void unwrapsAuthenticationPrincipal() {
        var authentication = new UsernamePasswordAuthenticationToken(USER, null, List.of());

        assertThat(CurrentUser.require(authentication)).isSameAs(USER);
    }

    @Test
    void rejectsNullPrincipal() {
        assertThatThrownBy(() -> CurrentUser.require(null)).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void rejectsApiKeyAuthentication() {
        var authentication = new UsernamePasswordAuthenticationToken("api-key:ci", null, List.of());

        assertThatThrownBy(() -> CurrentUser.require(authentication)).isInstanceOf(BadCredentialsException.class);
    }
}
