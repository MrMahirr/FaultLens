package com.faultlens.api.config;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Sets transaction independent PostgreSQL session settings on every pooled checkout. */
public final class TenantAwareDataSource extends DelegatingDataSource {
    private static final String SET_SCOPE = "SELECT set_config('app.workspace_id', ?, false), "
            + "set_config('app.project_id', ?, false), set_config('app.system', ?, false)";

    public TenantAwareDataSource(DataSource targetDataSource) {
        super(targetDataSource);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return initialize(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return initialize(super.getConnection(username, password));
    }

    /**
     * Temporarily enables {@code app.system} on the active transaction's connection for a single
     * JDBC query, then immediately restores the prior setting so the rest of the transaction stays
     * in its normal scope. Uses {@code is_local = true} so a rollback always clears the setting
     * even if the query fails and aborts the PostgreSQL transaction.
     *
     * <p>Accepts SQL directly rather than an arbitrary callback so no JPA/Hibernate flush can run
     * while elevated, and verifies both transaction binding and {@code current_setting} read-back
     * before executing the query.
     */
    public static <T> List<T> queryAsSystemInTransaction(JdbcTemplate jdbc, String reason, String sql,
                                                         Class<T> elementType, Object... args) {
        if (jdbc == null) {
            throw new IllegalArgumentException("JdbcTemplate must not be null");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("System scope reason must not be blank");
        }
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("System scope SQL must not be blank");
        }
        if (elementType == null) {
            throw new IllegalArgumentException("System scope elementType must not be null");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("System transaction scope requires an active transaction");
        }
        DataSource dataSource = jdbc.getDataSource();
        if (dataSource == null || !TransactionSynchronizationManager.hasResource(dataSource)) {
            throw new IllegalStateException("JdbcTemplate DataSource is not bound to the active transaction");
        }
        String previous = jdbc.queryForObject("SELECT current_setting('app.system', true)", String.class);
        jdbc.queryForObject("SELECT set_config('app.system', 'on', true)", String.class);
        String effective = jdbc.queryForObject("SELECT current_setting('app.system', true)", String.class);
        if (!"on".equals(effective)) {
            throw new IllegalStateException(
                    "System transaction scope did not take effect on JdbcTemplate connection (app.system="
                            + effective + ")");
        }
        Throwable failure = null;
        try {
            return jdbc.queryForList(sql, elementType, args);
        } catch (Throwable ex) {
            failure = ex;
            throw ex;
        } finally {
            String restore = previous == null ? "" : previous;
            if (failure == null) {
                jdbc.queryForObject("SELECT set_config('app.system', ?, true)", String.class, restore);
            } else {
                try {
                    jdbc.queryForObject("SELECT set_config('app.system', ?, true)", String.class, restore);
                } catch (Throwable ignored) {
                    // Transaction is already aborted; is_local=true resets app.system on rollback.
                }
            }
        }
    }

    private Connection initialize(Connection connection) throws SQLException {
        try {
            boolean autoCommit = connection.getAutoCommit();
            // set_config(..., false) is session scoped, so commit it before a caller transaction starts.
            if (!autoCommit) {
                connection.setAutoCommit(true);
            }
            TenantScope scope = TenantContext.current();
            try (PreparedStatement statement = connection.prepareStatement(SET_SCOPE)) {
                statement.setString(1, scope == null || scope.workspaceId() == null ? "" : scope.workspaceId().toString());
                statement.setString(2, scope == null || scope.projectId() == null ? "" : scope.projectId().toString());
                statement.setString(3, scope != null && scope.system() ? "on" : "");
                statement.execute();
            }
            if (!autoCommit) {
                connection.setAutoCommit(false);
            }
            return connection;
        } catch (Throwable failure) {
            try {
                connection.close();
            } catch (Throwable closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            if (failure instanceof SQLException sqlException) {
                throw sqlException;
            }
            if (failure instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new SQLException("Could not initialize tenant session settings", failure);
        }
    }
}
