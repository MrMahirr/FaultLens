package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.Configuration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** An upgrade with the old settings must stop before the first migration: the old version still runs then. */
class DatabaseLockConfigTest {
    private final DatabaseLockCheck check = mock(DatabaseLockCheck.class);
    private final Flyway flyway = mock(Flyway.class);

    @BeforeEach
    void setUp() {
        Configuration configuration = mock(Configuration.class);
        when(flyway.getConfiguration()).thenReturn(configuration);
        when(configuration.getPlaceholders()).thenReturn(Map.of("app_role", "some_role"));
    }

    private void migrate() {
        new DatabaseLockConfig().migrateWithCheckedRoles(check).migrate(flyway);
    }

    @Test
    void everythingIsCheckedBeforeTheMigrations() {
        migrate();

        var order = inOrder(check, flyway);
        order.verify(check).requireSchemaOwner();
        order.verify(check).requireRestrictedApplicationRole();
        order.verify(check).requirePreparedSchema("some_role");
        order.verify(flyway).migrate();
    }

    @Test
    void nothingIsMigratedWhenACheckFails() {
        for (Consumer<DatabaseLockCheck> failing : List.<Consumer<DatabaseLockCheck>>of(
                DatabaseLockCheck::requireRestrictedApplicationRole, DatabaseLockCheck::requireSchemaOwner,
                required -> required.requirePreparedSchema("some_role"))) {
            reset(check);
            failing.accept(doThrow(new IllegalStateException("refused")).when(check));
            assertThatThrownBy(this::migrate).hasMessage("refused");
        }
        verify(flyway, never()).migrate();
    }

    /** Also without Flyway, when partitions and retention need the owner all the same. */
    @Test
    void everythingIsCheckedAfterTheMigrations() throws Exception {
        new DatabaseLockConfig().databaseLockHolds(check).afterPropertiesSet();

        verify(check).requireSchemaOwner();
        verify(check).requireRestrictedApplicationRole();
        verify(check).requireLockInForce();
    }
}
