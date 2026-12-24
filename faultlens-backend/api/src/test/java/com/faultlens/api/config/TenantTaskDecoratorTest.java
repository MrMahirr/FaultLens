package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import org.junit.jupiter.api.Test;

class TenantTaskDecoratorTest {
    private final TenantTaskDecorator decorator = new TenantTaskDecorator();

    @Test
    void projectScopeIsPropagatedOutsideAndAcrossAnotherScope() {
        TenantScope submitted = new TenantScope(9L, 11L, false);
        Runnable task = TenantContext.runAs(9, 11, () -> decorator.decorate(() ->
                assertThat(TenantContext.current()).isEqualTo(submitted)));

        task.run();
        assertThat(TenantContext.current()).isNull();

        TenantContext.runAs(12, 14, () -> {
            task.run();
            assertThat(TenantContext.current()).isEqualTo(new TenantScope(12L, 14L, false));
        });
    }

    @Test
    void systemScopeIsPropagatedOutsideAndAcrossAnotherScope() {
        TenantScope submitted = new TenantScope(null, null, true);
        Runnable task = TenantContext.runAsSystem("test", () -> decorator.decorate(() ->
                assertThat(TenantContext.current()).isEqualTo(submitted)));

        task.run();
        assertThat(TenantContext.current()).isNull();

        TenantContext.runAs(12, 14, () -> {
            task.run();
            assertThat(TenantContext.current()).isEqualTo(new TenantScope(12L, 14L, false));
        });
    }

    @Test
    void absentScopeIsPropagatedOverAnExecutingThreadScope() {
        Runnable task = decorator.decorate(() -> assertThat(TenantContext.current()).isNull());

        task.run();
        assertThat(TenantContext.current()).isNull();

        TenantContext.runAs(9, 11, () -> {
            task.run();
            assertThat(TenantContext.current()).isEqualTo(new TenantScope(9L, 11L, false));
        });
    }

    @Test
    void restoresExecutingThreadScopeAfterTaskException() {
        TenantScope submitted = new TenantScope(3L, 5L, false);
        Runnable task = TenantContext.runAs(3, 5, () -> decorator.decorate(() -> {
            assertThat(TenantContext.current()).isEqualTo(submitted);
            throw new IllegalStateException("task failed");
        }));

        TenantContext.runAs(9, 11, () -> {
            assertThatThrownBy(task::run).isInstanceOf(IllegalStateException.class).hasMessage("task failed");
            assertThat(TenantContext.current()).isEqualTo(new TenantScope(9L, 11L, false));
        });
    }
}
