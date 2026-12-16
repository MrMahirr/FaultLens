package com.faultlens.api.it;

import static com.faultlens.api.it.WorkspaceMigrationIT.connection;
import static com.faultlens.api.it.WorkspaceMigrationIT.createDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.dropDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.migrate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** V43: users.locale is "not chosen" (NULL) until the person picks a language (P11 / 17). */
class UserLocaleMigrationIT extends AbstractIntegrationTest {
    private String database;

    @BeforeEach
    void atV42() throws SQLException {
        database = createDatabase();
        migrate(database, "42");
    }

    @AfterEach
    void drop() throws SQLException {
        dropDatabase(database);
    }

    @Test
    void resetsEveryStoredLocaleAndStopsDefaultingNewAccountsToTurkish() throws SQLException {
        try (Connection connection = connection(database); Statement s = connection.createStatement()) {
            s.execute("INSERT INTO users (username, password, role, locale) VALUES "
                    + "('ayse', 'x', 'VIEWER', 'tr'), ('john', 'x', 'VIEWER', 'en'), ('mert', 'x', 'VIEWER', DEFAULT)");

            migrate(database, "43");

            try (var rs = s.executeQuery("SELECT count(*) FROM users WHERE locale IS NOT NULL")) {
                rs.next();
                assertThat(rs.getLong(1)).isZero();
            }
            s.execute("INSERT INTO users (username, password, role) VALUES ('zeynep', 'x', 'VIEWER')");
            try (var rs = s.executeQuery("SELECT locale FROM users WHERE username = 'zeynep'")) {
                rs.next();
                assertThat(rs.getString(1)).isNull();
            }
            s.execute("UPDATE users SET locale = 'en' WHERE username = 'zeynep'");
            assertThatThrownBy(() -> s.execute("UPDATE users SET locale = 'fr' WHERE username = 'zeynep'"))
                    .isInstanceOf(SQLException.class);
        }
    }
}
