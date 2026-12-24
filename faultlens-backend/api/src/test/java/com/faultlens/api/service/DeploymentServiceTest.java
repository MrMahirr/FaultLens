package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.analyzer.model.Deployment;
import com.faultlens.analyzer.repository.DeploymentRepository;
import com.faultlens.api.dto.DeploymentDto;
import com.faultlens.api.mapper.ApiDtoMapper;
import com.faultlens.common.tenant.TenantContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DeploymentServiceTest {
    private final DeploymentRepository repository = mock(DeploymentRepository.class);
    private final DeploymentService service = new DeploymentService(repository, new ApiDtoMapper());

    @Test
    void aNewDeploymentBelongsToTheCurrentProjectAndNeverReusesAnId() {
        when(repository.save(any(Deployment.class))).thenAnswer(inv -> inv.getArgument(0));
        DeploymentDto request = new DeploymentDto();
        request.setId(77L); // would overwrite deployment 77 of whatever project it is in
        request.setServiceName("orders");

        TenantContext.runAs(4L, 6L, () -> service.create(request));

        ArgumentCaptor<Deployment> saved = ArgumentCaptor.forClass(Deployment.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getId()).isNull();
        assertThat(saved.getValue().getWorkspaceId()).isEqualTo(4L);
        assertThat(saved.getValue().getProjectId()).isEqualTo(6L);
        assertThat(saved.getValue().getServiceName()).isEqualTo("orders");
    }

    @Test
    void withoutAProjectNoDeploymentIsStored() {
        assertThatThrownBy(() -> service.create(new DeploymentDto())).isInstanceOf(IllegalStateException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void blankQueryMatchesEveryService() {
        assertThat(DeploymentService.containsPattern(null)).isEqualTo("%");
        assertThat(DeploymentService.containsPattern("  ")).isEqualTo("%");
    }

    @Test
    void queryIsLowerCasedTrimmedAndEscaped() {
        assertThat(DeploymentService.containsPattern(" Pay_Ment ")).isEqualTo("%pay!_ment%");
        assertThat(DeploymentService.containsPattern("100%")).isEqualTo("%100!%%");
        assertThat(DeploymentService.containsPattern("a!b")).isEqualTo("%a!!b%");
    }
}
