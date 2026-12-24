package com.faultlens.api.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.flyway.autoconfigure.FlywayDataSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;

/** Configures the tenant-aware application pool and isolated schema-maintenance pool. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MaintenanceDataSourceProperties.class)
public class DataSourceConfig {
    @Bean(defaultCandidate = false)
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource faultLensHikariDataSource(DataSourceProperties properties) {
        HikariDataSource dataSource = properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
        if (StringUtils.hasText(properties.getName())) {
            dataSource.setPoolName(properties.getName());
        }
        return dataSource;
    }

    @Bean
    @Primary
    DataSource dataSource(@Qualifier("faultLensHikariDataSource") HikariDataSource hikariDataSource) {
        return new TenantAwareDataSource(hikariDataSource);
    }

    @Bean(defaultCandidate = false)
    @Qualifier("maintenance")
    @FlywayDataSource
    HikariDataSource maintenanceDataSource(DataSourceProperties properties,
            MaintenanceDataSourceProperties maintenanceProperties) {
        HikariDataSource dataSource = properties.initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        MaintenanceDataSourceProperties.Credentials credentials = maintenanceProperties.resolveCredentials(
                properties.getUsername(), properties.getPassword());
        dataSource.setUsername(credentials.username());
        dataSource.setPassword(credentials.password());
        dataSource.setPoolName("faultlens-maintenance");
        // With the session-level lock, Flyway holds one connection for the advisory lock and history
        // table while the migration uses another. This is the minimum pool size; do not lower it.
        dataSource.setMaximumPoolSize(2);
        dataSource.setMinimumIdle(0);
        return dataSource;
    }

    @Bean(defaultCandidate = false)
    @Qualifier("maintenance")
    JdbcTemplate maintenanceJdbcTemplate(@Qualifier("maintenance") DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }
}
