package com.faultlens.api.it;

import static com.faultlens.api.it.WorkspaceMigrationIT.connection;
import static com.faultlens.api.it.WorkspaceMigrationIT.createDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.dropDatabase;
import static com.faultlens.api.it.WorkspaceMigrationIT.migrate;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** V52, V53: English columns, and the rule engine's earlier ASCII texts get their letters and English. */
class LocalizedTextsMigrationIT extends AbstractIntegrationTest {
    private String database;

    @BeforeEach
    void atV51() throws SQLException {
        database = createDatabase();
        migrate(database, "51");
    }

    @AfterEach
    void drop() throws SQLException {
        dropDatabase(database);
    }

    @Test
    void translatesExactlyTheRuleEnginesTexts() throws SQLException {
        String nullRoot = "Null referans erisimi. Nesne initialize edilmemis veya beklenmedik null deger dondurulmus.";
        String check = "Stack trace'deki ilk uygulama satirini kontrol et: ";
        String line = "at com.example.PaymentService.pay(PaymentService.java:42)";
        try (Connection connection = connection(database)) {
            insert(connection, "RULE_BASED", nullRoot, check + line);
            insert(connection, "RULE_BASED", nullRoot, check + "uygulama satiri bulunamadi");
            insert(connection, "RULE_BASED", "Sonsuz recursive cagri.",
                    "Stack trace'deki tekrar eden method cagrilarini incele, base case ekle.");
            insert(connection, "RULE_BASED", "JVM heap alani doldu.",
                    "JVM -Xmx parametresini artir, heap dump al ve memory leak analizi yap.");
            insert(connection, "RULE_BASED", "Veritabani baglanti havuzu yetersiz veya DB yanit vermiyor.",
                    "HikariCP pool boyutunu artir, uzun suren sorgulari ve connection leak'leri kontrol et.");
            insert(connection, "RULE_BASED", "Bagimli servis veya veritabanina ulasilamiyor.",
                    "Network policy, servis health durumu ve firewall kurallarini kontrol et.");
            insert(connection, "RULE_BASED", "Eksik bagimlilik veya classpath sorunu.",
                    "pom.xml / build.gradle bagimliliklarini ve deployment artifact'ini kontrol et.");
            insert(connection, "RULE_BASED", "Bilinmeyen hata",
                    "Log detaylarini, son deployment kayitlarini ve bagimli servis durumlarini birlikte incele.");
            // Untouched: an AI answer that happens to read like a rule's, and any other text.
            insert(connection, "AI", "Bilinmeyen hata", check + line);
            insert(connection, "RULE_BASED", "Bilinmeyen hata.", "Log detaylarini incele.");
            insert(connection, "RULE_BASED", null, null);

            migrate(database, "53");

            String nullRootTr = "Null referans erişimi. Nesne initialize edilmemiş veya beklenmedik null değer döndürülmüş.";
            String nullRootEn = "Null reference access. The object was not initialized, or an unexpected null value was returned.";
            String checkTr = "Stack trace'deki ilk uygulama satırını kontrol et: ";
            String checkEn = "Check the first application line in the stack trace: ";
            assertThat(rows(connection)).containsExactly(
                    row(nullRootTr, nullRootEn, checkTr + line, checkEn + line),
                    row(nullRootTr, nullRootEn, checkTr + "uygulama satırı bulunamadı",
                            checkEn + "no application line found"),
                    row("Sonsuz recursive çağrı.", "Endless recursive call.",
                            "Stack trace'deki tekrar eden method çağrılarını incele, base case ekle.",
                            "Look at the repeating method calls in the stack trace and add a base case."),
                    row("JVM heap alanı doldu.", "The JVM heap is full.",
                            "JVM -Xmx parametresini artır, heap dump al ve memory leak analizi yap.",
                            "Raise the JVM -Xmx setting, take a heap dump and analyze it for memory leaks."),
                    row("Veritabanı bağlantı havuzu yetersiz veya DB yanıt vermiyor.",
                            "The database connection pool is too small, or the database is not responding.",
                            "HikariCP pool boyutunu artır, uzun süren sorguları ve connection leak'leri kontrol et.",
                            "Raise the HikariCP pool size and look for long-running queries and connection leaks."),
                    row("Bağımlı servis veya veritabanına ulaşılamıyor.",
                            "A dependent service or the database cannot be reached.",
                            "Network policy, servis health durumu ve firewall kurallarını kontrol et.",
                            "Check the network policy, the health of the service and the firewall rules."),
                    row("Eksik bağımlılık veya classpath sorunu.", "A dependency is missing, or the classpath is wrong.",
                            "pom.xml / build.gradle bağımlılıklarını ve deployment artifact'ini kontrol et.",
                            "Check the dependencies in pom.xml / build.gradle and the deployment artifact."),
                    row("Bilinmeyen hata", "Unknown error",
                            "Log detaylarını, son deployment kayıtlarını ve bağımlı servis durumlarını birlikte incele.",
                            "Look at the log details, recent deployments and dependent services together."),
                    row("Bilinmeyen hata", null, check + line, null),
                    row("Bilinmeyen hata.", null, "Log detaylarini incele.", null),
                    row(null, null, null, null));
        }
    }

    private static void insert(Connection connection, String engine, String rootCause, String suggestion)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO analyses (workspace_id, project_id, engine_type, root_cause, suggestion) "
                        + "SELECT workspace_id, id, ?, ?, ? FROM projects ORDER BY id LIMIT 1")) {
            statement.setString(1, engine);
            statement.setString(2, rootCause);
            statement.setString(3, suggestion);
            assertThat(statement.executeUpdate()).isOne();
        }
    }

    private static List<String> row(String rootCause, String rootCauseEn, String suggestion, String suggestionEn) {
        return Arrays.asList(rootCause, rootCauseEn, suggestion, suggestionEn);
    }

    private static List<List<String>> rows(Connection connection) throws SQLException {
        List<List<String>> rows = new java.util.ArrayList<>();
        try (var statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT root_cause, root_cause_en, suggestion, suggestion_en FROM analyses ORDER BY id")) {
            while (rs.next()) {
                rows.add(row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)));
            }
        }
        return rows;
    }
}
