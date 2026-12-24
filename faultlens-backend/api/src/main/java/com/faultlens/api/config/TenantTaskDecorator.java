package com.faultlens.api.config;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import org.springframework.stereotype.Component;
import org.springframework.core.task.TaskDecorator;

/**
 * Transfers the submitting task's tenant scope to its execution thread.
 * Boot also installs task decorators on its scheduler; scheduled methods are registered at startup
 * with no tenant context and this decorator explicitly re-enters that absent scope on each run.
 */
@Component
public final class TenantTaskDecorator implements TaskDecorator {
    @Override
    public Runnable decorate(Runnable runnable) {
        TenantScope submittedScope = TenantContext.current();
        return () -> TenantContext.runWithScope(submittedScope, runnable);
    }
}
