package com.faultlens.analyzer.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.analyzer.rule.ClassNotFoundRule;
import com.faultlens.analyzer.rule.ConnectionTimeoutRule;
import com.faultlens.analyzer.rule.DatabaseConnectionRule;
import com.faultlens.analyzer.rule.NullPointerRule;
import com.faultlens.analyzer.rule.OutOfMemoryRule;
import com.faultlens.analyzer.rule.StackOverflowRule;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RuleBasedEngineTest {
    @Test
    void appliesFirstMatchingRuleByPriority() {
        RuleBasedEngine engine = new RuleBasedEngine(List.of(
                new ConnectionTimeoutRule(),
                new DatabaseConnectionRule(),
                new NullPointerRule(),
                new StackOverflowRule(),
                new OutOfMemoryRule(),
                new ClassNotFoundRule()));
        LogEntryDto entry = LogEntryDto.builder()
                .message("java.lang.NullPointerException")
                .stackTrace("at com.example.PaymentService.pay(PaymentService.java:42)")
                .build();

        AnalysisResult result = engine.analyze(entry, null);

        assertThat(result.matchedRule()).isEqualTo("NullPointerRule");
        assertThat(result.confidenceScore()).isEqualTo(0.9);
    }

    @Test
    void returnsUnknownWhenNoRuleMatches() {
        RuleBasedEngine engine = new RuleBasedEngine(List.of(new NullPointerRule()));

        AnalysisResult result = engine.analyze(LogEntryDto.builder().message("plain log").build(), null);

        assertThat(result.rootCause()).isEqualTo(new LocalizedText("Bilinmeyen hata", "Unknown error"));
        assertThat(result.confidenceScore()).isEqualTo(0.1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            java.lang.NullPointerException | Null referans erişimi. Nesne initialize edilmemiş veya beklenmedik null değer döndürülmüş. | Null reference access. The object was not initialized, or an unexpected null value was returned. | Stack trace'deki ilk uygulama satırını kontrol et: uygulama satırı bulunamadı | Check the first application line in the stack trace: no application line found
            java.lang.StackOverflowError | Sonsuz recursive çağrı. | Endless recursive call. | Stack trace'deki tekrar eden method çağrılarını incele, base case ekle. | Look at the repeating method calls in the stack trace and add a base case.
            java.lang.OutOfMemoryError | JVM heap alanı doldu. | The JVM heap is full. | JVM -Xmx parametresini artır, heap dump al ve memory leak analizi yap. | Raise the JVM -Xmx setting, take a heap dump and analyze it for memory leaks.
            SQLException: too many connections | Veritabanı bağlantı havuzu yetersiz veya DB yanıt vermiyor. | The database connection pool is too small, or the database is not responding. | HikariCP pool boyutunu artır, uzun süren sorguları ve connection leak'leri kontrol et. | Raise the HikariCP pool size and look for long-running queries and connection leaks.
            Connection refused | Bağımlı servis veya veritabanına ulaşılamıyor. | A dependent service or the database cannot be reached. | Network policy, servis health durumu ve firewall kurallarını kontrol et. | Check the network policy, the health of the service and the firewall rules.
            java.lang.ClassNotFoundException | Eksik bağımlılık veya classpath sorunu. | A dependency is missing, or the classpath is wrong. | pom.xml / build.gradle bağımlılıklarını ve deployment artifact'ini kontrol et. | Check the dependencies in pom.xml / build.gradle and the deployment artifact.
            plain log | Bilinmeyen hata | Unknown error | Log detaylarını, son deployment kayıtlarını ve bağımlı servis durumlarını birlikte incele. | Look at the log details, recent deployments and dependent services together.
            """, quoteCharacter = '"')
    void everyRuleAnswersInBothLanguages(String message, String rootCause, String rootCauseEn, String suggestion,
                                         String suggestionEn) {
        RuleBasedEngine engine = new RuleBasedEngine(List.of(
                new ConnectionTimeoutRule(), new DatabaseConnectionRule(), new NullPointerRule(),
                new StackOverflowRule(), new OutOfMemoryRule(), new ClassNotFoundRule()));

        AnalysisResult result = engine.analyze(LogEntryDto.builder().message(message).build(), null);

        assertThat(result.rootCause()).isEqualTo(new LocalizedText(rootCause, rootCauseEn));
        assertThat(result.suggestion()).isEqualTo(new LocalizedText(suggestion, suggestionEn));
    }

    @Test
    void theApplicationLineEndsTheSuggestionInBothLanguages() {
        LogEntryDto entry = LogEntryDto.builder()
                .stackTrace("java.lang.NullPointerException\n\tat java.util.Objects.requireNonNull(Objects.java:1)\n"
                        + "\tat com.example.PaymentService.pay(PaymentService.java:42)")
                .build();

        LocalizedText suggestion = new NullPointerRule().analyze(entry).suggestion();

        assertThat(suggestion.tr()).endsWith(": at com.example.PaymentService.pay(PaymentService.java:42)");
        assertThat(suggestion.en()).endsWith(": at com.example.PaymentService.pay(PaymentService.java:42)");
    }

    @Test
    void detectsRequiredRules() {
        LogEntryDto stackOverflow = LogEntryDto.builder().message("java.lang.StackOverflowError").build();
        LogEntryDto classpath = LogEntryDto.builder().message("java.lang.NoClassDefFoundError: com/example/Missing").build();
        LogEntryDto database = LogEntryDto.builder().message("SQLException: too many connections").build();

        assertThat(new StackOverflowRule().matches(stackOverflow)).isTrue();
        assertThat(new ClassNotFoundRule().matches(classpath)).isTrue();
        assertThat(new DatabaseConnectionRule().matches(database)).isTrue();
    }
}
