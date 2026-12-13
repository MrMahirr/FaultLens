package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.faultlens.collector.kafka.LogEventProducer;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.api.alarm.AlarmRulesChangedEvent;
import com.faultlens.processor.model.LogEntry;
import com.faultlens.processor.model.LogGroup;
import com.faultlens.processor.kafka.LogEventBatchProcessor;
import com.faultlens.processor.repository.LogEntryRepository;
import com.faultlens.processor.repository.LogGroupRepository;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Metrics;

/** Pipeline integration coverage for source-derived project identity and isolated project retries. */
class TenantPipelineIT extends AbstractIntegrationTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @Autowired
    private LogEventProducer producer;
    @Autowired
    private LogEntryRepository entries;
    @Autowired
    private LogGroupRepository groups;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Environment environment;
    @Autowired
    private ApplicationEventPublisher events;
    @Autowired
    private LogEventBatchProcessor batchProcessor;

    @Test
    void sameErrorInTwoProjectsMakesTwoGroups() throws Exception {
        ProjectSource first = createProjectSource();
        ProjectSource second = createProjectInNewProject();
        String marker = "tenant-shape-" + UUID.randomUUID();
        send(fromSource(first, error(marker)));
        send(fromSource(second, error(marker)));

        await().atMost(TIMEOUT).untilAsserted(() -> {
            List<LogGroup> matching = groups.findAll().stream()
                    .filter(group -> group.getFirstMessage() != null && group.getFirstMessage().contains(marker))
                    .toList();
            assertThat(matching).hasSize(2);
            assertThat(matching).extracting(LogGroup::getProjectId)
                    .containsExactlyInAnyOrder(first.scope().projectId(), second.scope().projectId());
        });
    }

    @Test
    void crossProjectMergeLinkNeverRoutesAnEntryToTheForeignGroup() throws Exception {
        ProjectSource projectOne = createProjectSource();
        ProjectSource projectTwo = createProjectInNewProject();
        String marker = "tenant-cross-merge-" + UUID.randomUUID();
        send(fromSource(projectOne, error(marker)));
        send(fromSource(projectTwo, error(marker)));

        await().atMost(TIMEOUT).untilAsserted(() -> {
            assertThat(groups.findAll().stream().filter(group -> group.getFirstMessage().contains(marker)))
                    .hasSize(2);
        });
        LogGroup sourceGroup = groups.findAll().stream()
                .filter(group -> group.getProjectId().equals(projectOne.scope().projectId())
                        && group.getFirstMessage().contains(marker))
                .findFirst().orElseThrow();
        LogGroup foreignGroup = groups.findAll().stream()
                .filter(group -> group.getProjectId().equals(projectTwo.scope().projectId())
                        && group.getFirstMessage().contains(marker))
                .findFirst().orElseThrow();
        jdbc.update("update log_groups set merged_into_id = ? where id = ?", foreignGroup.getId(), sourceGroup.getId());

        send(fromSource(projectOne, error(marker)));

        await().atMost(TIMEOUT).untilAsserted(() -> {
            List<LogEntry> projectOneEntries = entries.findAll().stream()
                    .filter(entry -> entry.getMessage().contains(marker)
                            && entry.getProjectId().equals(projectOne.scope().projectId()))
                    .toList();
            assertThat(projectOneEntries).hasSize(2);
            assertThat(projectOneEntries).extracting(LogEntry::getGroupId)
                    .containsOnly(sourceGroup.getId());
            assertThat(entries.findAll().stream().filter(entry -> entry.getMessage().contains(marker)
                    && entry.getProjectId().equals(projectTwo.scope().projectId())))
                    .extracting(LogEntry::getGroupId).containsOnly(foreignGroup.getId());
        });
    }

    @Test
    void messageWithoutProjectIsResolvedFromItsSource() throws Exception {
        ProjectSource source = createProjectInNewProject();
        String marker = "legacy-source-" + UUID.randomUUID();
        LogEventDto legacy = error(marker);
        legacy.setLabels(Map.of("sourceId", Long.toString(source.sourceId()), "project_id", "999999"));
        producer.send(legacy).get(10, TimeUnit.SECONDS);

        LogEntry stored = await().atMost(TIMEOUT).until(
                () -> entries.findAll().stream().filter(entry -> entry.getMessage().contains(marker)).findFirst().orElse(null),
                value -> value != null);
        assertThat(source.scope().projectId()).isNotEqualTo(1L);
        assertThat(stored.getProjectId()).isEqualTo(source.scope().projectId());
        assertThat(stored.getWorkspaceId()).isEqualTo(source.scope().workspaceId());
    }

    @Test
    void unresolvableMessageGoesToTheDlq() throws Exception {
        String marker = "tenant-dlq-" + UUID.randomUUID();
        double before = Metrics.counter("faultlens.logs.dlq").count();
        try (KafkaConsumer<String, String> consumer = dlqConsumer()) {
            consumer.subscribe(List.of("log-raw-dlq"));
            waitForAssignment(consumer);
            LogEventDto event = error(marker);
            event.setLabels(Map.of("sourceId", Long.toString(Long.MAX_VALUE)));
            send(event);

            String received = pollForMessage(consumer, marker);
            assertThat(received).contains(marker);
        }
        assertThat(Metrics.counter("faultlens.logs.dlq").count()).isGreaterThan(before);
    }

    @Test
    void failureOfOneProjectDoesNotAffectTheOthers() throws Exception {
        ProjectSource failing = createProjectInNewProject();
        ProjectSource succeeding = createProjectSource();
        String marker = "tenant-partial-" + UUID.randomUUID();
        try (KafkaConsumer<String, String> consumer = dlqConsumer()) {
            consumer.subscribe(List.of("log-raw-dlq"));
            waitForAssignment(consumer);
            LogEventDto invalidSource = fromSource(failing, error(marker + " failing"));
            // A mismatched workspace violates log_groups_project_workspace_fk on every attempt while
            // keeping both projects in one batchProcessor.process(...) call.
            invalidSource.setWorkspaceId(999_999_999L);
            invalidSource.setPodName("tenant-batch-" + marker);
            LogEventDto succeedingEvent = fromSource(succeeding, error(marker + " succeeding"));
            succeedingEvent.setPodName("tenant-batch-" + marker);
            batchProcessor.process(List.of(invalidSource, succeedingEvent));

            assertThat(pollForMessage(consumer, marker + " failing")).contains(marker + " failing");
            await().atMost(TIMEOUT).untilAsserted(() -> {
                List<LogEntry> stored = entries.findAll().stream()
                        .filter(entry -> entry.getMessage().contains(marker + " succeeding"))
                        .toList();
                assertThat(stored).hasSize(1);
                assertThat(stored.getFirst().getProjectId()).isEqualTo(succeeding.scope().projectId());
            });
            assertThat(entries.findAll().stream().filter(entry -> entry.getMessage().contains(marker + " failing")))
                    .isEmpty();
        }
    }

    @Test
    void ruleOfOneProjectIgnoresErrorsOfAnother() throws Exception {
        ProjectSource projectOne = createProjectSource();
        ProjectSource projectTwo = createProjectInNewProject();
        String token = adminToken();
        ResponseEntity<JsonNode> created = exchange(HttpMethod.POST, "/api/v1/alarms/rules", token,
                Map.of("name", "tenant-new-group-" + UUID.randomUUID(), "type", "NEW_GROUP", "severity", "ERROR",
                        "cooldown_sec", 0));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long ruleId = created.getBody().at("/data/id").asLong();
        try {
            jdbc.update("update alarm_rules set project_id = ? where id = ?", projectTwo.scope().projectId(), ruleId);
            events.publishEvent(new AlarmRulesChangedEvent(projectOne.scope().projectId()));
            events.publishEvent(new AlarmRulesChangedEvent(projectTwo.scope().projectId()));

            String marker = "tenant-rule-scope-" + UUID.randomUUID();
            send(fromSource(projectOne, error(marker)));
            LogEntry projectOneEntry = await().atMost(TIMEOUT).until(
                    () -> entries.findAll().stream()
                            .filter(entry -> entry.getMessage().contains(marker)
                                    && entry.getProjectId().equals(projectOne.scope().projectId()))
                            .findFirst().orElse(null),
                    value -> value != null);
            // Wait for analysis of project 1's group so all processor AFTER_COMMIT listeners
            // (including AlarmRuleEvaluator.onGroupCreated) are guaranteed to have finished.
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select count(*) from analyses where log_group_id = ?", Long.class, projectOneEntry.getGroupId()))
                    .isPositive());
            assertThat(jdbc.queryForObject("select count(*) from alarms where alarm_rule_id = ?",
                    Long.class, ruleId)).isZero();

            send(fromSource(projectTwo, error(marker)));

            await().atMost(TIMEOUT).untilAsserted(() -> {
                List<Long> alarmProjects = jdbc.queryForList(
                        "select project_id from alarms where alarm_rule_id = ?", Long.class, ruleId);
                assertThat(alarmProjects).containsExactly(projectTwo.scope().projectId());
                assertThat(jdbc.queryForObject("select count(*) from alarms where alarm_rule_id = ? and project_id = ?",
                        Long.class, ruleId, projectOne.scope().projectId())).isZero();
            });
        } finally {
            exchange(HttpMethod.DELETE, "/api/v1/alarms/rules/" + ruleId, token, null);
        }
    }

    @Test
    void analysisAndAlarmCarryTheProject() throws Exception {
        ProjectSource source = createProjectInNewProject();
        String marker = "tenant-analysis-alarm-" + UUID.randomUUID();
        send(fromSource(source, error(marker)));

        await().atMost(TIMEOUT).untilAsserted(() -> {
            assertThat(jdbc.queryForList("select project_id from analyses where source_id = ?", Long.class,
                    source.sourceId())).contains(source.scope().projectId());
            assertThat(jdbc.queryForList("select project_id from alarms where source_id = ? and rule_id = 'AI_ANALYSIS'",
                    Long.class, source.sourceId())).contains(source.scope().projectId());
            assertThat(jdbc.queryForList("select workspace_id from analyses where source_id = ?", Long.class,
                    source.sourceId())).contains(source.scope().workspaceId());
            assertThat(jdbc.queryForList("select workspace_id from alarms where source_id = ? and rule_id = 'AI_ANALYSIS'",
                    Long.class, source.sourceId())).contains(source.scope().workspaceId());
        });
    }

    @Test
    void deploymentOfAnotherProjectIsNotCorrelated() throws Exception {
        ProjectSource projectOne = createProjectSource();
        ProjectSource projectTwo = createProjectInNewProject();
        // PostgreSQL JDBC requires java.sql.Timestamp rather than a raw java.time.Instant on untyped JdbcTemplate params.
        jdbc.update("insert into deployments (service_name, version, deployed_at, workspace_id, project_id) "
                        + "values (?, ?, ?, ?, ?)", "tenant-it", "foreign-version",
                Timestamp.from(Instant.now().minusSeconds(30)),
                projectOne.scope().workspaceId(), projectOne.scope().projectId());
        String marker = "tenant-deployment-" + UUID.randomUUID();
        send(fromSource(projectTwo, error(marker)));

        await().atMost(TIMEOUT).untilAsserted(() -> {
            List<String> correlated = jdbc.queryForList("select affected_deployment from analyses "
                    + "where source_id = ? order by id desc limit 1", String.class, projectTwo.sourceId());
            assertThat(correlated).hasSize(1);
            assertThat(correlated.getFirst()).isNull();
        });
    }

    @Test
    void triggeringAnalysisThroughApiLoadsTheGroupsProjectScope() throws Exception {
        ProjectSource source = createProjectInNewProject();
        String marker = "tenant-manual-analysis-" + UUID.randomUUID();
        send(fromSource(source, error(marker)));
        LogGroup group = await().atMost(TIMEOUT).until(
                () -> groups.findAll().stream().filter(candidate -> candidate.getFirstMessage().contains(marker)
                        && candidate.getProjectId().equals(source.scope().projectId())).findFirst().orElse(null),
                value -> value != null);

        ResponseEntity<JsonNode> response = exchangeInProject(source.scope().projectId(), HttpMethod.POST,
                "/api/v1/analyses/trigger/" + group.getId(), adminToken(), null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().at("/data/id").asLong()).isPositive();
        assertThat(jdbc.queryForList("select project_id from analyses where log_group_id = ? order by id desc limit 1",
                Long.class, group.getId())).contains(source.scope().projectId());
    }

    private ProjectSource createProjectInNewProject() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Long projectId = jdbc.queryForObject("""
                insert into projects (workspace_id, slug, name) values (1, ?, ?) returning id
                """, Long.class, "tenant-" + suffix, "Tenant " + suffix);
        Long sourceId = jdbc.queryForObject("""
                insert into log_sources (name, type, config, enabled, workspace_id, project_id)
                values (?, 'HTTP', '{}'::jsonb, true, 1, ?) returning id
                """, Long.class, "tenant-source-" + suffix, projectId);
        return new ProjectSource(sourceId, new TenantScope(1L, projectId, false));
    }

    private KafkaConsumer<String, String> dlqConsumer() {
        Map<String, Object> properties = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, environment.getRequiredProperty("spring.kafka.bootstrap-servers"),
                ConsumerConfig.GROUP_ID_CONFIG, "tenant-dlq-it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new KafkaConsumer<>(properties);
    }

    private static String pollForMessage(KafkaConsumer<String, String> consumer, String marker) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() - deadline < 0) {
            for (var record : consumer.poll(Duration.ofMillis(250))) {
                if (record.value() != null && record.value().contains(marker)) {
                    return record.value();
                }
            }
        }
        throw new AssertionError("Timed out waiting for DLQ message " + marker);
    }

    private static void waitForAssignment(KafkaConsumer<String, String> consumer) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (consumer.assignment().isEmpty() && System.nanoTime() - deadline < 0) {
            consumer.poll(Duration.ofMillis(250));
        }
        assertThat(consumer.assignment()).isNotEmpty();
    }

    private void send(LogEventDto event) throws Exception {
        producer.send(event).get(10, TimeUnit.SECONDS);
    }

    private static LogEventDto error(String marker) {
        return LogEventDto.builder().id(UUID.randomUUID().toString()).severity(Severity.ERROR)
                .serviceName("tenant-it").message("java.lang.IllegalStateException: " + marker)
                .rawLine("java.lang.IllegalStateException: " + marker).timestamp(Instant.now()).build();
    }
}
