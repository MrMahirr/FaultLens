package com.faultlens.api.config;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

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
