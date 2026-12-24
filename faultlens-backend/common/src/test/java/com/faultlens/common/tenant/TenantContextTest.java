package com.faultlens.common.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class TenantContextTest {
    @AfterEach
    void clearTransactionState() {
        TransactionSynchronizationManager.clear();
    }

    @Test
    void nestingRestoresPreviousScope() {
        TenantScope outer = new TenantScope(1L, 2L, false);
        TenantContext.runAs(1, 2, () -> {
            TenantContext.runAs(3, 4, () -> assertThat(TenantContext.current())
                    .isEqualTo(new TenantScope(3L, 4L, false)));
            assertThat(TenantContext.current()).isEqualTo(outer);
        });
        assertThat(TenantContext.current()).isNull();
    }

    @Test
    void restoresScopeAfterException() {
        TenantContext.runAs(1, 2, () -> {
            assertThatIllegalStateException()
                    .isThrownBy(() -> TenantContext.runAs(3, 4, () -> { throw new IllegalStateException("failed"); }));
            assertThat(TenantContext.current()).isEqualTo(new TenantScope(1L, 2L, false));
        });
        assertThat(TenantContext.current()).isNull();
    }

    @Test
    void switchingScopeInsideATransactionFails() {
        TenantContext.runAs(1, 2, () -> {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            assertThatIllegalStateException().isThrownBy(() -> TenantContext.runAs(3, 4, () -> { }));
        });
    }

    @Test
    void sameScopeInsideATransactionIsAllowed() {
        TenantContext.runAs(1, 2, () -> {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            TenantContext.runAs(1, 2, () ->
                    assertThat(TenantContext.current()).isEqualTo(new TenantScope(1L, 2L, false)));
        });
    }

    @Test
    void requireProjectIdNeedsProjectScope() {
        assertThatIllegalStateException().isThrownBy(TenantContext::requireProjectId);
        TenantContext.runAsSystem("maintenance", () -> assertThatIllegalStateException()
                .isThrownBy(TenantContext::requireProjectId));
    }

    @Test
    void requireProjectScopeNeedsWorkspaceAndProject() {
        assertThatIllegalStateException().isThrownBy(TenantContext::requireProjectScope);
        TenantContext.runAsSystem("maintenance", () -> assertThatIllegalStateException()
                .isThrownBy(TenantContext::requireProjectScope));
        TenantContext.runWithScope(new TenantScope(null, 2L, false), () -> assertThatIllegalStateException()
                .isThrownBy(TenantContext::requireProjectScope));
        assertThat(TenantContext.runAs(1, 2, TenantContext::requireProjectScope))
                .isEqualTo(new TenantScope(1L, 2L, false));
    }

    @Test
    void runAsSupplierReturnsValueAndRestoresScope() {
        assertThat(TenantContext.runAs(1, 2, () -> "value")).isEqualTo("value");
        assertThat(TenantContext.current()).isNull();
    }
}
