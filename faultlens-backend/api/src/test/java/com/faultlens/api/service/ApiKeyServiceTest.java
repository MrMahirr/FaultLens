package com.faultlens.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.ApiKey;
import com.faultlens.api.repository.ApiKeyRepository;
import com.faultlens.api.security.ApiKeyTokens;
import com.faultlens.collector.repository.LogSourceRepository;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ApiKeyServiceTest {
    /** A request with a key has no project until the key is found; its use belongs to that project. */
    @Test
    void onlyTheLookupIsDoneInTheSystemScope() {
        List<TenantScope> scopes = new ArrayList<>();
        ApiKeyTokens.Generated token = ApiKeyTokens.generate();
        ApiKeyRepository repository = mock(ApiKeyRepository.class);
        when(repository.findByPrefix(token.prefix())).thenAnswer(call -> {
            scopes.add(TenantContext.current());
            return Optional.of(ApiKey.builder().id(3L).workspaceId(4L).projectId(6L).name("ci").prefix(token.prefix())
                    .secretHash(token.hash()).scopes("logs:ingest").build());
        });
        when(repository.markUsed(eq(3L), any(), eq("127.0.0.1"))).thenAnswer(call -> {
            scopes.add(TenantContext.current());
            return 1;
        });
        ApiKeyService service = new ApiKeyService(repository, mock(LogSourceRepository.class), mock(AccountNames.class),
                projectId -> { });

        service.recordUse(service.verify(token.token()).orElseThrow(), "127.0.0.1");

        assertThat(scopes).containsExactly(new TenantScope(null, null, true), new TenantScope(4L, 6L, false));
        assertThat(TenantContext.current()).isNull();
    }
}
