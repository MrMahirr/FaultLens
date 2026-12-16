package com.faultlens.api.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.account.AuthProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for startup URL validation in {@link GoogleLoginConfig} (L2 &amp; L3).
 */
class GoogleLoginConfigTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "https://api.faultlens.com",
        "https://api.faultlens.com/",
        "https://api.faultlens.com:8443/sub",
        "http://localhost:3500",
        "http://localhost",
        "http://127.0.0.1:8080"
    })
    void acceptsHttpsAndLocalhostHttp(String url) {
        String normalized = GoogleLoginConfig.requireHttpsOrLocalhost(url, "test.prop");
        assertThat(normalized).doesNotEndWith("/");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "   ",
        "http://api.faultlens.com",
        "http://localhost.evil.com",
        "http://127.0.0.1.evil.com",
        "http://evil@localhost:3500",
        "ftp://api.faultlens.com",
        "/relative/path",
        "not a url"
    })
    void rejectsBlankNonHttpsOrMalformedUrls(String url) {
        assertThatThrownBy(() -> GoogleLoginConfig.requireHttpsOrLocalhost(url, "test.prop"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void clientRegistrationFailsFastWhenApiPublicUrlIsBlankOrNonHttps() {
        GoogleLoginConfig config = new GoogleLoginConfig();

        AuthProperties blankUrl = enabledProps();
        blankUrl.setApiPublicUrl("");
        assertThatThrownBy(() -> config.clientRegistrationRepository(blankUrl))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("api-public-url");

        AuthProperties plainHttp = enabledProps();
        plainHttp.setApiPublicUrl("http://api.faultlens.com");
        assertThatThrownBy(() -> config.clientRegistrationRepository(plainHttp))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("api-public-url");
    }

    @Test
    void clientRegistrationRefusesNonHttpsIssuerOverrideOutsideLocalhost() {
        GoogleLoginConfig config = new GoogleLoginConfig();

        AuthProperties badIssuer = enabledProps();
        badIssuer.setGoogleIssuerUri("http://idp.evil.example");
        assertThatThrownBy(() -> config.clientRegistrationRepository(badIssuer))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("google-issuer-uri");
    }

    private static AuthProperties enabledProps() {
        AuthProperties props = new AuthProperties();
        props.setGoogleClientId("client-id");
        props.setGoogleClientSecret("client-secret");
        props.setApiPublicUrl("https://api.faultlens.com");
        return props;
    }
}
