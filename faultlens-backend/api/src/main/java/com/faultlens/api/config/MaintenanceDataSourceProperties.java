package com.faultlens.api.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Optional schema-owner credentials, with a paired-value check before the pool is created. */
@ConfigurationProperties("faultlens.datasource.maintenance")
public class MaintenanceDataSourceProperties {
    private String username = "";
    private String password = "";

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    /** Uses the main credentials only when both owner credentials are absent. */
    Credentials resolveCredentials(String mainUsername, String mainPassword) {
        boolean hasUsername = hasText(username);
        boolean hasPassword = hasText(password);
        if (hasUsername != hasPassword) {
            throw new IllegalStateException("DB_OWNER_USER and DB_OWNER_PASS must both be set or both be empty");
        }
        return hasUsername ? new Credentials(username, password) : new Credentials(mainUsername, mainPassword);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    record Credentials(String username, String password) {
    }
}
