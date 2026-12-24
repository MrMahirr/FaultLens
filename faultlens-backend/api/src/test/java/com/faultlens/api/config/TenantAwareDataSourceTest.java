package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class TenantAwareDataSourceTest {
    @AfterEach
    void clearTransactionState() {
        TransactionSynchronizationManager.clear();
    }

    @Test
    void closesConnectionWhenSettingTenantScopeFails() throws Exception {
        AtomicBoolean closed = new AtomicBoolean();
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("execute")) {
                        throw new SQLException("set_config failed");
                    }
                    return null;
                });
        Connection connection = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAutoCommit" -> true;
                    case "prepareStatement" -> statement;
                    case "close" -> {
                        closed.set(true);
                        yield null;
                    }
                    case "isClosed" -> closed.get();
                    default -> null;
                });
        AbstractDataSource target = new AbstractDataSource() {
            @Override
            public Connection getConnection() {
                return connection;
            }

            @Override
            public Connection getConnection(String username, String password) {
                return connection;
            }
        };

        assertThatThrownBy(() -> new TenantAwareDataSource(target).getConnection())
                .isInstanceOf(SQLException.class)
                .hasMessage("set_config failed");

        assertThat(closed.get()).isTrue();
    }

    @Test
    void queryAsSystemInTransactionRejectsMissingTransaction() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        assertThatThrownBy(() -> TenantAwareDataSource.queryAsSystemInTransaction(
                jdbc, "unit-test", "SELECT 1", Long.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("active transaction");
    }

    @Test
    void queryAsSystemInTransactionRejectsUnboundDataSource() {
        DataSource otherDataSource = mock(DataSource.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(otherDataSource);
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThatThrownBy(() -> TenantAwareDataSource.queryAsSystemInTransaction(
                jdbc, "unit-test", "SELECT 1", Long.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not bound to the active transaction");

        verify(jdbc, never()).queryForList(anyString(), any(Class.class), any(Object[].class));
    }

    @Test
    void queryAsSystemInTransactionRejectsFailedReadBackAndDoesNotRunQuery() {
        DataSource dataSource = mock(DataSource.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(dataSource);
        when(jdbc.queryForObject("SELECT current_setting('app.system', true)", String.class))
                .thenReturn("", "");
        when(jdbc.queryForObject("SELECT set_config('app.system', 'on', true)", String.class))
                .thenReturn("on");
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.bindResource(dataSource, new Object());
        try {
            assertThatThrownBy(() -> TenantAwareDataSource.queryAsSystemInTransaction(
                    jdbc, "unit-test", "SELECT id FROM log_groups FOR UPDATE", Long.class, 42L))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("did not take effect");

            verify(jdbc, never()).queryForList(anyString(), any(Class.class), any(Object[].class));
        } finally {
            TransactionSynchronizationManager.unbindResourceIfPossible(dataSource);
        }
    }

    @Test
    void queryAsSystemInTransactionRunsQueryAndRestoresSettingWhenReadBackSucceeds() {
        DataSource dataSource = mock(DataSource.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.getDataSource()).thenReturn(dataSource);
        when(jdbc.queryForObject("SELECT current_setting('app.system', true)", String.class))
                .thenReturn("", "on");
        when(jdbc.queryForObject("SELECT set_config('app.system', 'on', true)", String.class))
                .thenReturn("on");
        when(jdbc.queryForList("SELECT id FROM log_groups WHERE assignee_user_id = ? FOR UPDATE", Long.class, 7L))
                .thenReturn(List.of(10L, 20L));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.bindResource(dataSource, new Object());
        try {
            List<Long> ids = TenantAwareDataSource.queryAsSystemInTransaction(
                    jdbc, "unit-test", "SELECT id FROM log_groups WHERE assignee_user_id = ? FOR UPDATE",
                    Long.class, 7L);

            assertThat(ids).containsExactly(10L, 20L);
            verify(jdbc).queryForObject("SELECT set_config('app.system', ?, true)", String.class, "");
        } finally {
            TransactionSynchronizationManager.unbindResourceIfPossible(dataSource);
        }
    }
}
