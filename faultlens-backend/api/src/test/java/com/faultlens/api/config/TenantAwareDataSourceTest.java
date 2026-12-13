package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.AbstractDataSource;

class TenantAwareDataSourceTest {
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

        org.assertj.core.api.Assertions.assertThat(closed.get()).isTrue();
    }
}
