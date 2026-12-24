package com.faultlens.collector.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.collector.model.LogSource;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SourceHealthReporterTest {
    private final LogSource source = LogSource.builder().id(7L).workspaceId(4L).projectId(6L).build();

    /** Adapter threads have no scope; the database shows them no source at all (P11 / 8). */
    @Test
    void writesInTheProjectOfTheSource() {
        List<TenantScope> scopes = new ArrayList<>();
        LogSourceRepository repository = mock(LogSourceRepository.class);
        SourceLeaseManager leases = mock(SourceLeaseManager.class);
        when(leases.instanceId()).thenReturn("here");
        when(repository.updateStatus(eq(7L), any(), any())).thenAnswer(call -> {
            scopes.add(TenantContext.current());
            return 1;
        });
        when(repository.recordError(eq(7L), any(), any(), any())).thenAnswer(call -> {
            scopes.add(TenantContext.current());
            return 1;
        });
        SourceHealthReporter health = new SourceHealthReporter(repository, leases);

        health.connected(source);
        health.error(source, "refused");
        health.idle(source);

        TenantScope project = new TenantScope(4L, 6L, false);
        assertThat(scopes).containsExactly(project, project, project);
        assertThat(TenantContext.current()).isNull();
    }
}
