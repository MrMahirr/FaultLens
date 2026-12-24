package com.faultlens.analyzer.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.faultlens.analyzer.correlation.DeploymentCorrelator;
import com.faultlens.analyzer.correlation.DeploymentCorrelator.DeploymentCorrelation;
import com.faultlens.analyzer.engine.AiAnalysisEngine;
import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.analyzer.engine.RuleBasedEngine;
import com.faultlens.analyzer.model.Analysis;
import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.text.LocalizedText;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantKafkaHeaders;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.model.LogGroup;
import com.faultlens.processor.repository.LogGroupRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

class AnalyzerServiceTest {
    private RuleBasedEngine ruleBasedEngine;
    private AiAnalysisEngine aiAnalysisEngine;
    private DeploymentCorrelator deploymentCorrelator;
    private AnalysisRepository analysisRepository;
    private LogGroupRepository logGroupRepository;
    private KafkaTemplate<String, AnalysisResultDto> kafkaTemplate;
    private AnalyzerService service;
    private final AtomicBoolean preferAi = new AtomicBoolean(true);
    private final AtomicBoolean inTransaction = new AtomicBoolean(false);
    private final List<String> phases = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ruleBasedEngine = mock(RuleBasedEngine.class);
        aiAnalysisEngine = mock(AiAnalysisEngine.class);
        deploymentCorrelator = mock(DeploymentCorrelator.class);
        analysisRepository = mock(AnalysisRepository.class);
        logGroupRepository = mock(LogGroupRepository.class);
        kafkaTemplate = mock(KafkaTemplate.class);
        inTransaction.set(false);
        phases.clear();

        service = new AnalyzerService(
                ruleBasedEngine,
                Optional.of(aiAnalysisEngine),
                Optional.of(preferAi::get),
                deploymentCorrelator,
                analysisRepository,
                logGroupRepository,
                kafkaTemplate,
                recordingTx("read"),
                recordingTx("write")
        );
    }

    private TransactionOperations recordingTx(String label) {
        return new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                assertThat(inTransaction.compareAndSet(false, true))
                        .as("nested transaction should not occur").isTrue();
                phases.add(label + "-begin");
                try {
                    TransactionStatus status = new SimpleTransactionStatus();
                    return action.doInTransaction(status);
                } finally {
                    inTransaction.set(false);
                    phases.add(label + "-end");
                }
            }
        };
    }

    @Test
    void analyzeThrowsExceptionWhenGroupNotFound() {
        LogEntryDto entry = LogEntryDto.builder().groupId(1L).build();
        when(logGroupRepository.findByIdAndProjectId(1L, 1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> inProject(1L, () -> service.analyze(entry)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Log group not found: 1");
    }

    @Test
    void analyzeChoosesBestResultAndSaves() {
        LogEntryDto entry = LogEntryDto.builder()
                .id(100L)
                .groupId(1L)
                .build();

        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setWorkspaceId(7L);
        group.setProjectId(11L);
        when(logGroupRepository.findByIdAndProjectId(1L, 11L)).thenReturn(Optional.of(group));

        AnalysisResult ruleResult = new AnalysisResult("Rule Cause", "Rule Suggestion", null, 0.8, "RULE");
        AnalysisResult aiResult = new AnalysisResult("AI Cause", "AI Suggestion", null, 0.95, "AI");

        when(ruleBasedEngine.analyze(eq(entry), eq(group))).thenReturn(ruleResult);
        when(aiAnalysisEngine.isAvailable()).thenReturn(true);
        when(aiAnalysisEngine.analyze(eq(entry), eq(group))).thenReturn(aiResult);

        when(deploymentCorrelator.correlate(entry)).thenReturn(Optional.empty());

        Analysis savedAnalysis = Analysis.builder()
                .id(500L)
                .workspaceId(7L)
                .projectId(11L)
                .logGroupId(1L)
                .logEntryId(100L)
                .rootCause("AI Cause")
                .suggestion("AI Suggestion")
                .confidenceScore(0.95)
                .engineType("AI")
                .analyzedAt(Instant.now())
                .build();
        when(analysisRepository.save(any(Analysis.class))).thenReturn(savedAnalysis);

        AnalysisResultDto result = TenantContext.runAs(7L, 11L, () -> service.analyze(entry));

        assertThat(result).isNotNull();
        assertThat(result.getRootCause()).isEqualTo("AI Cause");
        assertThat(result.getConfidenceScore()).isEqualTo(0.95);
        assertThat(result.getEngineType()).isEqualTo("AI");

        ArgumentCaptor<Analysis> savedCaptor = ArgumentCaptor.forClass(Analysis.class);
        verify(analysisRepository).save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().getWorkspaceId()).isEqualTo(7L);
        assertThat(savedCaptor.getValue().getProjectId()).isEqualTo(11L);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, AnalysisResultDto>> recordCaptor =
                (ArgumentCaptor<ProducerRecord<String, AnalysisResultDto>>) (ArgumentCaptor<?>)
                        ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(recordCaptor.capture());
        ProducerRecord<String, AnalysisResultDto> record = recordCaptor.getValue();
        assertThat(record.topic()).isEqualTo("log-analysis");
        assertThat(record.key()).isEqualTo("1");
        assertThat(record.value()).isSameAs(result);
        assertThat(TenantKafkaHeaders.read(record.headers())).contains(new TenantScope(7L, 11L, false));
        assertThat(new String(record.headers().lastHeader(TenantKafkaHeaders.WORKSPACE_ID).value(), StandardCharsets.UTF_8))
                .isEqualTo("7");
        assertThat(new String(record.headers().lastHeader(TenantKafkaHeaders.PROJECT_ID).value(), StandardCharsets.UTF_8))
                .isEqualTo("11");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theEnglishTextsReachTheStoredAnalysisAndTheKafkaRecord() {
        preferAi.set(false);
        LogEntryDto entry = LogEntryDto.builder().id(100L).groupId(1L).build();
        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setWorkspaceId(1L);
        group.setProjectId(1L);
        when(logGroupRepository.findByIdAndProjectId(1L, 1L)).thenReturn(Optional.of(group));
        when(ruleBasedEngine.analyze(eq(entry), eq(group))).thenReturn(new AnalysisResult(
                new LocalizedText("Kök neden", "Root cause"), new LocalizedText("Öneri", "Suggestion"),
                null, 0.8, "RULE_BASED", "Rule"));
        when(deploymentCorrelator.correlate(entry)).thenReturn(Optional.empty());
        when(analysisRepository.save(any(Analysis.class))).thenAnswer(inv -> inv.getArgument(0));

        inProject(1L, () -> service.analyze(entry));

        ArgumentCaptor<Analysis> saved = ArgumentCaptor.forClass(Analysis.class);
        verify(analysisRepository).save(saved.capture());
        assertThat(saved.getValue().getRootCauseEn()).isEqualTo("Root cause");
        assertThat(saved.getValue().getSuggestionEn()).isEqualTo("Suggestion");
        ArgumentCaptor<ProducerRecord<String, AnalysisResultDto>> sent =
                (ArgumentCaptor<ProducerRecord<String, AnalysisResultDto>>) (ArgumentCaptor<?>)
                        ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(sent.capture());
        assertThat(sent.getValue().value().getRootCauseEn()).isEqualTo("Root cause");
        assertThat(sent.getValue().value().getSuggestionEn()).isEqualTo("Suggestion");
    }

    @Test
    void ruleBasedPreferenceNeverCallsTheAiEngine() {
        // Settings → default engine = "rule": the AI engine must not be called (cost, data egress).
        preferAi.set(false);
        LogEntryDto entry = LogEntryDto.builder().id(100L).groupId(1L).build();
        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setWorkspaceId(1L);
        group.setProjectId(1L);
        when(logGroupRepository.findByIdAndProjectId(1L, 1L)).thenReturn(Optional.of(group));
        when(ruleBasedEngine.analyze(eq(entry), eq(group)))
                .thenReturn(new AnalysisResult("Rule Cause", "Rule Suggestion", null, 0.4, "RULE_BASED"));
        when(aiAnalysisEngine.isAvailable()).thenReturn(true);
        when(deploymentCorrelator.correlate(entry)).thenReturn(Optional.empty());
        when(analysisRepository.save(any(Analysis.class))).thenAnswer(inv -> inv.getArgument(0));

        AnalysisResultDto result = inProject(1L, () -> service.analyze(entry));

        assertThat(result.getEngineType()).isEqualTo("RULE_BASED");
        verify(aiAnalysisEngine, never()).analyze(any(), any());
    }

    @Test
    void analyzeAppliesDeploymentCorrelationConfidencePenalty() {
        LogEntryDto entry = LogEntryDto.builder()
                .id(100L)
                .groupId(1L)
                .build();

        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setWorkspaceId(1L);
        group.setProjectId(1L);
        when(logGroupRepository.findByIdAndProjectId(1L, 1L)).thenReturn(Optional.of(group));

        AnalysisResult ruleResult = new AnalysisResult("Rule Cause", "Rule Suggestion", null, 0.8, "RULE");

        when(ruleBasedEngine.analyze(eq(entry), eq(group))).thenReturn(ruleResult);
        when(aiAnalysisEngine.isAvailable()).thenReturn(false);

        DeploymentCorrelation correlation = new DeploymentCorrelation("v1.1", 0.3);
        when(deploymentCorrelator.correlate(entry)).thenReturn(Optional.of(correlation));

        Analysis savedAnalysis = Analysis.builder()
                .id(500L)
                .logGroupId(1L)
                .logEntryId(100L)
                .rootCause("Rule Cause")
                .suggestion("Rule Suggestion")
                .affectedDeployment("v1.1")
                .confidenceScore(0.5) // 0.8 - 0.3 = 0.5
                .engineType("RULE")
                .analyzedAt(Instant.now())
                .build();
        when(analysisRepository.save(any(Analysis.class))).thenReturn(savedAnalysis);

        AnalysisResultDto result = inProject(1L, () -> service.analyze(entry));

        assertThat(result.getConfidenceScore()).isEqualTo(0.5);
        assertThat(result.getAffectedDeployment()).isEqualTo("v1.1");
    }

    @Test
    void analyzeRejectsAGroupFromAnotherProjectAsNotFound() {
        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setProjectId(2L);
        when(logGroupRepository.findByIdAndProjectId(1L, 2L)).thenReturn(Optional.of(group));

        assertThatThrownBy(() -> inProject(1L, () -> service.analyze(LogEntryDto.builder().groupId(1L).build())))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Log group not found");
    }

    @Test
    void analyzeGroupKeepsAnExistingScopeAndHidesForeignGroups() {
        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setProjectId(2L);
        when(logGroupRepository.findByIdAndProjectId(1L, 2L)).thenReturn(Optional.of(group));

        assertThatThrownBy(() -> inProject(1L, () -> service.analyzeGroup(1L)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Log group not found: 1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void enginesRunOutsideTransactionsAndKafkaRecordIsSentAfterWriteCommits() {
        LogEntryDto entry = LogEntryDto.builder().id(100L).groupId(1L).build();
        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setWorkspaceId(7L);
        group.setProjectId(11L);
        when(logGroupRepository.findByIdAndProjectId(1L, 11L)).thenReturn(Optional.of(group));
        when(aiAnalysisEngine.isAvailable()).thenReturn(true);
        when(ruleBasedEngine.analyze(eq(entry), eq(group))).thenAnswer(inv -> {
            assertThat(inTransaction.get()).as("rule engine must not run in a transaction").isFalse();
            phases.add("rule-engine");
            return new AnalysisResult("Rule", "Fix", null, 0.5, "RULE_BASED");
        });
        when(aiAnalysisEngine.analyze(eq(entry), eq(group))).thenAnswer(inv -> {
            assertThat(inTransaction.get()).as("AI engine must not run in a transaction").isFalse();
            phases.add("ai-engine");
            return new AnalysisResult("AI", "AI Fix", null, 0.9, "AI");
        });
        when(deploymentCorrelator.correlate(entry)).thenReturn(Optional.empty());
        when(analysisRepository.save(any(Analysis.class))).thenAnswer(inv -> {
            assertThat(inTransaction.get()).as("save must run inside write transaction").isTrue();
            phases.add("save");
            Analysis a = inv.getArgument(0);
            a.setId(99L);
            return a;
        });
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenAnswer(inv -> {
            assertThat(inTransaction.get()).as("Kafka event must be sent after commit").isFalse();
            phases.add("kafka-send");
            return null;
        });

        TenantContext.runAs(7L, 11L, () -> service.analyze(entry));

        assertThat(phases).containsExactly(
                "read-begin", "read-end",
                "rule-engine", "ai-engine",
                "write-begin", "save", "write-end",
                "kafka-send");
    }

    @Test
    void analyzeThrowsNotFoundAndWritesNothingIfGroupWasDeletedDuringEngineCall() {
        LogEntryDto entry = LogEntryDto.builder().id(100L).groupId(1L).build();
        LogGroup group = new LogGroup();
        group.setId(1L);
        group.setWorkspaceId(1L);
        group.setProjectId(1L);
        // Present in Tx 1, gone when Tx 2 re-checks.
        when(logGroupRepository.findByIdAndProjectId(1L, 1L))
                .thenReturn(Optional.of(group))
                .thenReturn(Optional.empty());
        when(ruleBasedEngine.analyze(eq(entry), eq(group)))
                .thenReturn(new AnalysisResult("Rule", "Fix", null, 0.7, "RULE_BASED"));
        when(aiAnalysisEngine.isAvailable()).thenReturn(false);

        assertThatThrownBy(() -> inProject(1L, () -> service.analyze(entry)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Log group not found: 1");

        verify(analysisRepository, never()).save(any());
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void analyzeReturnsSavedResultAndLogsErrorWhenKafkaSendThrowsSynchronously() {
        LogEntryDto entry = LogEntryDto.builder().id(100L).groupId(42L).build();
        LogGroup group = new LogGroup();
        group.setId(42L);
        group.setWorkspaceId(7L);
        group.setProjectId(11L);
        when(logGroupRepository.findByIdAndProjectId(42L, 11L)).thenReturn(Optional.of(group));
        when(ruleBasedEngine.analyze(eq(entry), eq(group)))
                .thenReturn(new AnalysisResult("Rule Cause", "Rule Fix", null, 0.8, "RULE_BASED"));
        when(aiAnalysisEngine.isAvailable()).thenReturn(false);
        when(deploymentCorrelator.correlate(entry)).thenReturn(Optional.empty());
        Analysis savedAnalysis = Analysis.builder()
                .id(500L)
                .workspaceId(7L)
                .projectId(11L)
                .logGroupId(42L)
                .logEntryId(100L)
                .rootCause("Rule Cause")
                .suggestion("Rule Fix")
                .confidenceScore(0.8)
                .engineType("RULE_BASED")
                .analyzedAt(Instant.now())
                .build();
        when(analysisRepository.save(any(Analysis.class))).thenReturn(savedAnalysis);
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenThrow(new RuntimeException("kafka broker unreachable"));

        Logger logger = (Logger) LoggerFactory.getLogger(AnalyzerService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            AnalysisResultDto result = TenantContext.runAs(7L, 11L, () -> service.analyze(entry));

            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(500L);
            assertThat(result.getLogGroupId()).isEqualTo(42L);
            assertThat(result.getRootCause()).isEqualTo("Rule Cause");
            verify(analysisRepository).save(any(Analysis.class));
            List<ILoggingEvent> errors = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.ERROR)
                    .toList();
            assertThat(errors).hasSize(1);
            assertThat(errors.getFirst().getFormattedMessage()).contains("42");
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static <T> T inProject(long projectId, Supplier<T> work) {
        return TenantContext.runAs(1L, projectId, work);
    }
}
