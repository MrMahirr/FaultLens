package com.faultlens.api.service;

import com.faultlens.analyzer.model.Deployment;
import com.faultlens.analyzer.repository.DeploymentRepository;
import com.faultlens.api.dto.DeploymentDto;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.common.dto.PagedResponse;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class DeploymentService {
    private final DeploymentRepository repository;
    private final ApiDtoMapper mapper;

    /**
     * Lists the project's deployment history, newest first. {@code query} matches the service name anywhere,
     * case-insensitively (LIKE wildcards in it are literal); {@code environment} is an exact
     * match. Blank or null means no filter.
     */
    @Transactional(readOnly = true)
    public PagedResponse<DeploymentDto> list(String query, String environment, int page, int size) {
        Page<DeploymentDto> result = repository.search(
                        TenantContext.requireProjectId(),
                        containsPattern(query),
                        environment == null ? "" : environment.trim(),
                        PageRequest.of(page, size))
                .map(mapper::toDeploymentDto);
        return PagedResponse.<DeploymentDto>builder()
                .content(result.getContent())
                .page(result.getNumber())
                .size(result.getSize())
                .totalElements(result.getTotalElements())
                .totalPages(result.getTotalPages())
                .hasNext(result.hasNext())
                .build();
    }

    /** "pay_ment" → "%pay!_ment%": a lower-case LIKE pattern with ! as escape character. */
    static String containsPattern(String query) {
        if (query == null || query.isBlank()) {
            return "%";
        }
        String escaped = query.trim().toLowerCase(Locale.ROOT)
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }

    /**
     * Creates a deployment record in the current project.
     */
    public DeploymentDto create(DeploymentDto deployment) {
        TenantScope tenant = TenantContext.requireProjectScope();
        Deployment entity = mapper.toDeploymentEntity(deployment);
        // With an id from the request, save() would overwrite that row, whichever project it is in.
        entity.setId(null);
        entity.setWorkspaceId(tenant.workspaceId());
        entity.setProjectId(tenant.projectId());
        return mapper.toDeploymentDto(repository.save(entity));
    }
}
