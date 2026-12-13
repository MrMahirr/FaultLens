package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MaintenanceDataSourcePropertiesTest {
    @Test
    void emptyOwnerCredentialsFallBackToMainCredentials() {
        MaintenanceDataSourceProperties properties = new MaintenanceDataSourceProperties();

        assertThat(properties.resolveCredentials("app-user", "app-password"))
                .isEqualTo(new MaintenanceDataSourceProperties.Credentials("app-user", "app-password"));
    }

    @Test
    void completeOwnerCredentialsAreUsed() {
        MaintenanceDataSourceProperties properties = new MaintenanceDataSourceProperties();
        properties.setUsername("owner-user");
        properties.setPassword("owner-password");

        assertThat(properties.resolveCredentials("app-user", "app-password"))
                .isEqualTo(new MaintenanceDataSourceProperties.Credentials("owner-user", "owner-password"));
    }

    @Test
    void partialOwnerCredentialsFailWithoutPrintingThePassword() {
        MaintenanceDataSourceProperties properties = new MaintenanceDataSourceProperties();
        properties.setUsername("owner");
        properties.setPassword("");

        assertThatThrownBy(() -> properties.resolveCredentials("app", "secret-main-password"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("DB_OWNER_USER and DB_OWNER_PASS must both be set or both be empty")
                .satisfies(error -> assertThat(error.getMessage()).doesNotContain("secret-main-password"));
    }

    @Test
    void ownerPasswordWithoutOwnerUserIsRejected() {
        MaintenanceDataSourceProperties properties = new MaintenanceDataSourceProperties();
        properties.setPassword("secret-owner-password");

        assertThatThrownBy(() -> properties.resolveCredentials("app", "secret-main-password"))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(error -> assertThat(error.getMessage())
                        .doesNotContain("secret-owner-password", "secret-main-password"));
    }
}
