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
import com.faultlens.processor.model.LogGroup;
import com.faultlens.processor.repository.LogGroupRepository;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnalyzerService {
    private final RuleBasedEngine ruleBasedEngine;
    private final Optional<AiAnalysisEngine> aiAnalysisEngine;
    private final Optional<EnginePreference> enginePreference;
    private final DeploymentCorrelator deploymentCorrelator;
    private final AnalysisRepository analysisRepository;
    private final LogGroupRepository logGroupRepository;
    private final KafkaTemplate<String, AnalysisResultDto> analysisKafkaTemplate;
    private final ObjectProvider<AnalyzerService> self;

    public AnalyzerService(RuleBasedEngine ruleBasedEngine, Optional<AiAnalysisEngine> aiAnalysisEngine,
                           Optional<EnginePreference> enginePreference, DeploymentCorrelator deploymentCorrelator,
                           AnalysisRepository analysisRepository, LogGroupRepository logGroupRepository,
                           KafkaTemplate<String, AnalysisResultDto> analysisKafkaTemplate,
                           ObjectProvider<AnalyzerService> self) {
        this.ruleBasedEngine = ruleBasedEngine;
        this.aiAnalysisEngine = aiAnalysisEngine;
        this.enginePreference = enginePreference;
        this.deploymentCorrelator = deploymentCorrelator;
        this.analysisRepository = analysisRepository;
        this.logGroupRepository = logGroupRepository;
        this.analysisKafkaTemplate = analysisKafkaTemplate;
        this.self = self;
    }

    /**
     * Analyzes a log entry, persists the result and publishes it.
     */
    @Transactional
    public AnalysisResultDto analyze(LogEntryDto entry) {
        long projectId = TenantContext.requireProjectId();
        LogGroup group = logGroupRepository.findById(entry.getGroupId())
                .orElseThrow(() -> new ResourceNotFoundException("Log group not found: " + entry.getGroupId()));
        if (!Objects.equals(group.getProjectId(), projectId)) {
            throw new ResourceNotFoundException("Log group not found: " + entry.getGroupId());
        }
        long started = System.nanoTime();
        AnalysisResult result = selectBestResult(
                ruleBasedEngine.analyze(entry, group),
                aiAnalysisEngine
                        .filter(AiAnalysisEngine::isAvailable)
                        .filter(engine -> enginePreference.map(EnginePreference::preferAi).orElse(true))
                        .map(engine -> engine.analyze(entry, group))
                        .orElse(null));
        // faultlens_analysis_duration_seconds{engine} (P08): engines incl. the AI round trip
        Timer.builder("faultlens.analysis.duration")
                .tag("engine", result.engineType() == null ? "unknown" : result.engineType())
                .register(Metrics.globalRegistry)
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        result = applyDeploymentCorrelation(entry, result);
        Analysis saved = analysisRepository.save(Analysis.builder()
                .workspaceId(group.getWorkspaceId())
                .projectId(group.getProjectId())
                .logGroupId(group.getId())
                .logEntryId(entry.getId())
                .sourceId(group.getSourceId())
                .rootCause(result.rootCause())
                .suggestion(result.suggestion())
                .affectedDeployment(result.affectedDeployment())
                .confidenceScore(result.confidenceScore())
                .engineType(result.engineType())
                .analyzedAt(Instant.now())
                .build());
        AnalysisResultDto dto = toDto(saved);
        var record = new ProducerRecord<String, AnalysisResultDto>(
                "log-analysis", String.valueOf(dto.getLogGroupId()), dto);
        TenantKafkaHeaders.write(record.headers(), group.getWorkspaceId(), group.getProjectId());
        analysisKafkaTemplate.send(record);
        return dto;
    }

    /**
     * Triggers analysis for a group without a concrete log entry.
     */
    public AnalysisResultDto analyzeGroup(Long groupId) {
        LogGroup group = logGroupRepository.findById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Log group not found: " + groupId));
        var currentScope = TenantContext.current();
        if (currentScope != null) {
            if (currentScope.system() || !Objects.equals(currentScope.projectId(), group.getProjectId())) {
                throw new ResourceNotFoundException("Log group not found: " + groupId);
            }
            return analyzeInScope(groupId, group);
        }
        return TenantContext.runAs(group.getWorkspaceId(), group.getProjectId(), () -> analyzeInScope(groupId, group));
    }

    private AnalysisResultDto analyzeInScope(Long groupId, LogGroup group) {
        LogEntryDto entry = LogEntryDto.builder()
                .groupId(groupId)
                .message(group.getFirstMessage())
                .severity(group.getSeverity())
                .timestamp(group.getLastSeenAt())
                .build();
        return self.getObject().analyze(entry);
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
}
