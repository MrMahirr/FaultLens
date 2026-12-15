package com.faultlens.api.service;

import com.faultlens.analyzer.model.Analysis;
import com.faultlens.analyzer.repository.AnalysisRepository;
import com.faultlens.analyzer.service.AnalyzerService;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.common.dto.AnalysisResultDto;
import com.faultlens.common.dto.PagedResponse;
import com.faultlens.common.exception.ResourceNotFoundException;
import com.faultlens.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AnalysisQueryService {
    private final AnalysisRepository repository;
    private final AnalyzerService analyzerService;
    private final ApiDtoMapper mapper;

    /**
     * Lists the project's analyses, optionally filtered by sourceId.
     */
    public PagedResponse<AnalysisResultDto> list(Long sourceId, int page, int size) {
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "analyzedAt"));
        long projectId = TenantContext.requireProjectId();
        Page<Analysis> result = sourceId != null
                ? repository.findByProjectIdAndSourceId(projectId, sourceId, pageRequest)
                : repository.findByProjectId(projectId, pageRequest);

        return PagedResponse.<AnalysisResultDto>builder()
                .content(result.map(mapper::toAnalysisDto).getContent())
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .hasNext(result.hasNext())
                .build();
    }

    /**
     * Deletes the project's history, for one source or (without sourceId) all of it.
     */
    @Transactional
    public void deleteHistory(Long sourceId) {
        long projectId = TenantContext.requireProjectId();
        if (sourceId != null) {
            repository.deleteByProjectIdAndSourceId(projectId, sourceId);
        } else {
            repository.deleteByProjectId(projectId);
        }
    }

    /**
     * Returns analysis detail.
     */
    public AnalysisResultDto get(Long id) {
        return repository.findByIdAndProjectId(id, TenantContext.requireProjectId())
                .map(mapper::toAnalysisDto)
                .orElseThrow(() -> new ResourceNotFoundException("Analysis not found: " + id));
    }

    /**
     * Triggers analysis for a group.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AnalysisResultDto trigger(Long groupId) {
        return analyzerService.analyzeGroup(groupId);
    }
}
