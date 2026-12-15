package com.faultlens.api.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Runs the {@link DatabaseLockCheck} twice, both times before anything is served or consumed.
 *
 * <ul>
 *   <li>Before the migrations: an upgrade with the old settings, or of a database that is not
 *       prepared, must stop while the old version can still be started again.</li>
 *   <li>After them: only now everything exists that can be checked. Also covers installations that
 *       migrate separately ({@code spring.flyway.enabled=false}); partitions and retention need the
 *       owner there as well.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class DatabaseLockConfig {
    /** The placeholder of V32 names the role it gives rights to. */
    private static final String APP_ROLE = "app_role";

    @Bean
    FlywayMigrationStrategy migrateWithCheckedRoles(DatabaseLockCheck check) {
        return flyway -> {
            check.requireSchemaOwner();
            check.requireRestrictedApplicationRole();
            check.requirePreparedSchema(flyway.getConfiguration().getPlaceholders().get(APP_ROLE));
            flyway.migrate();
        };
    }

    @Bean
    @DependsOnDatabaseInitialization
    InitializingBean databaseLockHolds(DatabaseLockCheck check) {
        return () -> {
            check.requireSchemaOwner();
            check.requireRestrictedApplicationRole();
            check.requireLockInForce();
        };
    }
}
