package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.repository.LogEntryRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Verifies Hibernate reads database supplied tenant ids before a new source is streamed. */
class CollectorSourceTenantIT extends AbstractIntegrationTest {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private LogEntryRepository entries;
    @Autowired
    private Environment environment;

    @Test
    void sourceCreatedThroughApiHasItsProjectWhenCollectorStarts() throws Exception {
        Path file = Files.createTempFile("faultlens-source-tenant-", ".log");
        String marker = "source-tenant-" + UUID.randomUUID();
        String config = "{\"logFilePath\":\"" + file.toString().replace("\\", "\\\\") + "\"}";
        Long sourceId = null;
        try (KafkaConsumer<String, String> rawConsumer = rawConsumer()) {
            rawConsumer.subscribe(List.of("log-raw"));
            waitForAssignment(rawConsumer);
            ResponseEntity<JsonNode> response = exchange(HttpMethod.POST, "/api/v1/sources", adminToken(),
                    Map.of("name", "tenant-source-" + marker, "type", "LOCAL_FILE", "config", config, "enabled", true));
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            sourceId = response.getBody().at("/data/id").asLong();
            Long workspaceId = jdbc.queryForObject("select workspace_id from log_sources where id = ?", Long.class, sourceId);
            Long projectId = jdbc.queryForObject("select project_id from log_sources where id = ?", Long.class, sourceId);

            Thread.sleep(1200L);
            Files.writeString(file, "java.lang.IllegalStateException: " + marker + System.lineSeparator(),
                    StandardOpenOption.WRITE, StandardOpenOption.APPEND);
            String raw = pollForMessage(rawConsumer, marker);
            JsonNode event = new ObjectMapper().readTree(raw);
            // Assert on the raw Kafka message itself so SourceProjectResolver cannot mask a missing @Generated readback.
            assertThat(event.at("/workspace_id").isIntegralNumber()).isTrue();
            assertThat(event.at("/project_id").isIntegralNumber()).isTrue();
            assertThat(event.at("/workspace_id").asLong()).isEqualTo(workspaceId);
            assertThat(event.at("/project_id").asLong()).isEqualTo(projectId);

            LogEntry entry = await().atMost(Duration.ofSeconds(60)).until(
                    () -> entries.findAll().stream().filter(value -> value.getMessage().contains(marker)).findFirst().orElse(null),
                    value -> value != null);
            assertThat(entry.getSourceId()).isEqualTo(sourceId);
            assertThat(entry.getWorkspaceId()).isEqualTo(workspaceId);
            assertThat(entry.getProjectId()).isEqualTo(projectId);
        } finally {
            if (sourceId != null) {
                exchange(HttpMethod.DELETE, "/api/v1/sources/" + sourceId, adminToken(), null);
            }
            Files.deleteIfExists(file);
        }
    }

    private KafkaConsumer<String, String> rawConsumer() {
        Map<String, Object> properties = new HashMap<>();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                environment.getRequiredProperty("spring.kafka.bootstrap-servers"));
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "source-tenant-it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new KafkaConsumer<>(properties);
    }

    private static void waitForAssignment(KafkaConsumer<String, String> consumer) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (consumer.assignment().isEmpty() && System.nanoTime() - deadline < 0) {
            consumer.poll(Duration.ofMillis(250));
        }
        assertThat(consumer.assignment()).isNotEmpty();
    }

    private static String pollForMessage(KafkaConsumer<String, String> consumer, String marker) {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() - deadline < 0) {
            for (var record : consumer.poll(Duration.ofMillis(250))) {
                if (record.value() != null && record.value().contains(marker)) {
                    return record.value();
                }
            }
        }
        throw new AssertionError("Timed out waiting for raw source event " + marker);
    }
}
