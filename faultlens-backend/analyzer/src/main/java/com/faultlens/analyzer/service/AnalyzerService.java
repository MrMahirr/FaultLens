package com.faultlens.analyzer.service;

import com.faultlens.analyzer.correlation.DeploymentCorrelator;
import com.faultlens.analyzer.correlation.DeploymentCorrelator.DeploymentCorrelation;
import com.faultlens.analyzer.engine.AiAnalysisEngine;
import com.faultlens.analyzer.engine.AnalysisResult;
import com.faultlens.analyzer.engine.EnginePreference;
import com.faultlens.analyzer.engine.RuleBasedEngine;
import com.faultlens.analyzer.model.Analysis;
import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.dto.LogEntryDto;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantKafkaHeaders;
import com.faultlens.common.tenant.TenantScope;
import com.faultlens.processor.model.LogGroup;
import com.faultlens.processor.repository.LogGroupRepository;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
public class AnalyzerService {
    private final RuleBasedEngine ruleBasedEngine;
    private final Optional<AiAnalysisEngine> aiAnalysisEngine;
    private final Optional<EnginePreference> enginePreference;
    private final DeploymentCorrelator deploymentCorrelator;
    private final AnalysisRepository analysisRepository;
    private final LogGroupRepository logGroupRepository;
    private final KafkaTemplate<String, AnalysisResultDto> analysisKafkaTemplate;
    private final TransactionOperations readTransaction;
    private final TransactionOperations writeTransaction;

    @Autowired
    public AnalyzerService(RuleBasedEngine ruleBasedEngine, Optional<AiAnalysisEngine> aiAnalysisEngine,
                           Optional<EnginePreference> enginePreference, DeploymentCorrelator deploymentCorrelator,
                           AnalysisRepository analysisRepository, LogGroupRepository logGroupRepository,
                           KafkaTemplate<String, AnalysisResultDto> analysisKafkaTemplate,
                           PlatformTransactionManager transactionManager) {
        this(ruleBasedEngine, aiAnalysisEngine, enginePreference, deploymentCorrelator,
                analysisRepository, logGroupRepository, analysisKafkaTemplate,
                readOnlyTemplate(transactionManager), new TransactionTemplate(transactionManager));
    }

    AnalyzerService(RuleBasedEngine ruleBasedEngine, Optional<AiAnalysisEngine> aiAnalysisEngine,
                    Optional<EnginePreference> enginePreference, DeploymentCorrelator deploymentCorrelator,
                    AnalysisRepository analysisRepository, LogGroupRepository logGroupRepository,
                    KafkaTemplate<String, AnalysisResultDto> analysisKafkaTemplate,
                    TransactionOperations readTransaction, TransactionOperations writeTransaction) {
        this.ruleBasedEngine = ruleBasedEngine;
        this.aiAnalysisEngine = aiAnalysisEngine;
        this.enginePreference = enginePreference;
        this.deploymentCorrelator = deploymentCorrelator;
        this.analysisRepository = analysisRepository;
        this.logGroupRepository = logGroupRepository;
        this.analysisKafkaTemplate = analysisKafkaTemplate;
        this.readTransaction = readTransaction;
        this.writeTransaction = writeTransaction;
    }

    private static TransactionTemplate readOnlyTemplate(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        return template;
    }

    /**
     * Analyzes a log entry, persists the result and publishes it after commit.
     *
     * <p>Runs outside any outer transaction ({@link Propagation#NOT_SUPPORTED}) so the external AI
     * engine call never holds a database transaction or connection pool slot: required state is
     * loaded in a short read-only transaction, engines run without a connection, the result is
     * saved in a second short transaction (re-checking that the group still exists in the current
     * project), and the {@code log-analysis} Kafka record is sent only after commit.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AnalysisResultDto analyze(LogEntryDto entry) {
        TenantScope scope = TenantContext.requireProjectScope();
        LoadedContext loaded = loadForAnalysis(entry.getGroupId());
        return runEnginesAndSave(scope, entry, loaded);
    }

    /**
     * Triggers analysis for a group of the current project without a concrete log entry.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AnalysisResultDto analyzeGroup(Long groupId) {
        TenantScope scope = TenantContext.requireProjectScope();
        LoadedContext loaded = loadForAnalysis(groupId);
        LogGroup group = loaded.group();
        LogEntryDto entry = LogEntryDto.builder()
                .groupId(groupId)
                .message(group.getFirstMessage())
                .severity(group.getSeverity())
                .timestamp(group.getLastSeenAt())
                .build();
        return runEnginesAndSave(scope, entry, loaded);
    }

    private LoadedContext loadForAnalysis(Long groupId) {
        return readTransaction.execute(status -> {
            LogGroup group = findGroup(groupId);
            boolean useAi = aiAnalysisEngine.filter(AiAnalysisEngine::isAvailable).isPresent()
                    && enginePreference.map(EnginePreference::preferAi).orElse(true);
            return new LoadedContext(group, useAi);
        });
    }

    private AnalysisResultDto runEnginesAndSave(TenantScope scope, LogEntryDto entry, LoadedContext loaded) {
        LogGroup group = loaded.group();
        long started = System.nanoTime();
        AnalysisResult result = selectBestResult(
                ruleBasedEngine.analyze(entry, group),
                loaded.useAi()
                        ? aiAnalysisEngine.map(engine -> engine.analyze(entry, group)).orElse(null)
                        : null);
        // faultlens_analysis_duration_seconds{engine} (P08): engines incl. the AI round trip
        Timer.builder("faultlens.analysis.duration")
                .tag("engine", result.engineType() == null ? "unknown" : result.engineType())
                .register(Metrics.globalRegistry)
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);

        SavedAnalysis saved = saveResult(scope, entry, result);

        var record = new ProducerRecord<String, AnalysisResultDto>(
                "log-analysis", String.valueOf(saved.dto().getLogGroupId()), saved.dto());
        TenantKafkaHeaders.write(record.headers(), saved.workspaceId(), saved.projectId());
        try {
            analysisKafkaTemplate.send(record);
        } catch (Exception ex) {
            log.error("Failed to publish analysis event for log group {}", saved.dto().getLogGroupId(), ex);
        }
        return saved.dto();
    }

    private SavedAnalysis saveResult(TenantScope scope, LogEntryDto entry, AnalysisResult engineResult) {
        try {
            return writeTransaction.execute(status -> {
                // Re-verify the group still exists in this project; if it was deleted while the
                // engines ran, fail with the same 404 as an unknown group.
                LogGroup currentGroup = findGroup(entry.getGroupId());
                AnalysisResult correlated = applyDeploymentCorrelation(entry, engineResult);
                Analysis saved = analysisRepository.save(Analysis.builder()
                        .workspaceId(currentGroup.getWorkspaceId())
                        .projectId(currentGroup.getProjectId())
                        .logGroupId(currentGroup.getId())
                        .logEntryId(entry.getId())
                        .sourceId(currentGroup.getSourceId())
                        .rootCause(correlated.rootCause().tr())
                        .rootCauseEn(correlated.rootCause().en())
                        .suggestion(correlated.suggestion().tr())
                        .suggestionEn(correlated.suggestion().en())
                        .affectedDeployment(correlated.affectedDeployment())
                        .confidenceScore(correlated.confidenceScore())
                        .engineType(correlated.engineType())
                        .analyzedAt(Instant.now())
                        .build());
                return new SavedAnalysis(toDto(saved), currentGroup.getWorkspaceId(), currentGroup.getProjectId());
            });
        } catch (DataIntegrityViolationException ex) {
            Boolean exists = readTransaction.execute(status ->
                    logGroupRepository.findByIdAndProjectId(entry.getGroupId(), scope.projectId()).isPresent());
            if (!Boolean.TRUE.equals(exists)) {
                throw new ResourceNotFoundException("Log group not found: " + entry.getGroupId());
            }
            throw ex;
        }
    }

    /** A group of another project is as unknown as one that does not exist. */
    private LogGroup findGroup(Long groupId) {
        return logGroupRepository.findByIdAndProjectId(groupId, TenantContext.requireProjectId())
                .orElseThrow(() -> new ResourceNotFoundException("Log group not found: " + groupId));
    }

    /**
     * Converts analysis entity to DTO.
     */
    public AnalysisResultDto toDto(Analysis analysis) {
        return AnalysisResultDto.builder()
                .id(analysis.getId())
                .logGroupId(analysis.getLogGroupId())
                .logEntryId(analysis.getLogEntryId())
                .sourceId(analysis.getSourceId())
                .rootCause(analysis.getRootCause())
                .suggestion(analysis.getSuggestion())
                .rootCauseEn(analysis.getRootCauseEn())
                .suggestionEn(analysis.getSuggestionEn())
                .affectedDeployment(analysis.getAffectedDeployment())
                .confidenceScore(analysis.getConfidenceScore())
                .engineType(analysis.getEngineType())
                .analyzedAt(analysis.getAnalyzedAt())
                .build();
    }

    private AnalysisResult selectBestResult(AnalysisResult ruleBased, AnalysisResult ai) {
        if (ai == null || ai.confidenceScore() == null) {
            return ruleBased;
        }
        double ruleConfidence = ruleBased.confidenceScore() == null ? 0.0 : ruleBased.confidenceScore();
        return ai.confidenceScore() > ruleConfidence ? ai : ruleBased;
    }

    private AnalysisResult applyDeploymentCorrelation(LogEntryDto entry, AnalysisResult result) {
        return deploymentCorrelator.correlate(entry)
                .map(correlation -> withCorrelation(result, correlation))
                .orElse(result);
    }

    private AnalysisResult withCorrelation(AnalysisResult result, DeploymentCorrelation correlation) {
        double confidence = result.confidenceScore() == null ? 0.0 : result.confidenceScore();
        double adjustedConfidence = Math.max(0.0, confidence - correlation.confidencePenalty());
        return result.withCorrelation(correlation.affectedDeployment(), adjustedConfidence);
    }

    private record LoadedContext(LogGroup group, boolean useAi) {
    }

    private record SavedAnalysis(AnalysisResultDto dto, Long workspaceId, Long projectId) {
    }
}
