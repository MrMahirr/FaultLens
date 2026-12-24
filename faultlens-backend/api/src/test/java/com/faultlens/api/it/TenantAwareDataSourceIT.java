package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.config.TenantAwareDataSource;
import com.faultlens.api.service.LogPartitionMaintenance;
import com.faultlens.api.service.LogRetentionJob;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@TestPropertySource(properties = {
        "spring.datasource.hikari.maximum-pool-size=1",
        "spring.datasource.hikari.minimum-idle=0"
})
class TenantAwareDataSourceIT extends AbstractIntegrationTest {
    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    @Qualifier("maintenance")
    private DataSource maintenance;

    @Autowired
    @Qualifier("applicationTaskExecutor")
    private AsyncTaskExecutor executor;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    @Qualifier("maintenance")
    private JdbcTemplate maintenanceJdbc;

    @Autowired
    private Flyway flyway;

    @Autowired
    private LogPartitionMaintenance partitionMaintenance;

    @Autowired
    private LogRetentionJob retentionJob;

    @Autowired
    private JpaTransactionManager jpaTransactionManager;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private HealthEndpoint healthEndpoint;

    @Test
    void pooledConnectionNeverKeepsThePreviousTenant() {
        TenantContext.runAs(8, 13, () -> {
            assertThat(workspaceSetting()).isEqualTo("8");
            assertThat(projectSetting()).isEqualTo("13");
        });
        assertUnscoped();

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        TenantContext.runAs(8, 13, () -> transaction.executeWithoutResult(status -> {
            assertThat(workspaceSetting()).isEqualTo("8");
            assertThat(projectSetting()).isEqualTo("13");
            status.setRollbackOnly();
        }));
        assertUnscoped();

        TenantContext.runAs(8, 13, () -> {
            assertThat(workspaceSetting()).isEqualTo("8");
            assertThat(projectSetting()).isEqualTo("13");
            assertThatThrownBy(() -> jdbc.queryForObject("SELECT 1 / 0", Integer.class));
        });
        assertUnscoped();

        TenantContext.runAs(8, 13, () -> transaction.executeWithoutResult(status -> {
            assertThat(workspaceSetting()).isEqualTo("8");
            assertThat(projectSetting()).isEqualTo("13");
            assertThatThrownBy(() -> jdbc.queryForObject("SELECT 1 / 0", Integer.class));
            status.setRollbackOnly();
        }));
        assertUnscoped();

        TenantContext.runAsSystem("test", () -> {
            assertThat(systemSetting()).isEqualTo("on");
            assertThat(workspaceSetting()).isEmpty();
            assertThat(projectSetting()).isEmpty();
        });
        assertUnscoped();
    }

    @Test
    void asyncTasksInheritTheScopeAndLeaveTheNextTaskUnscoped() throws Exception {
        CompletableFuture<TenantScope> scoped = TenantContext.runAs(8, 13,
                () -> executor.submitCompletable(TenantContext::current));
        assertThat(scoped.get(10, TimeUnit.SECONDS)).isEqualTo(new TenantScope(8L, 13L, false));
        assertThat(executor.submitCompletable(TenantContext::current).get(10, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void applicationAndMaintenanceComponentsUseTheirIntendedPools() {
        assertThat(dataSource).isInstanceOf(TenantAwareDataSource.class);
        assertThat(jdbc.getDataSource()).isSameAs(dataSource);
        assertThat(maintenance).isNotSameAs(dataSource);
        assertThat(jpaTransactionManager.getDataSource()).isSameAs(dataSource);
        assertThat(flyway.getConfiguration().getDataSource()).isSameAs(maintenance);
        assertThat(maintenanceJdbc.getDataSource()).isSameAs(maintenance);
        assertThat(ReflectionTestUtils.getField(partitionMaintenance, "jdbc")).isSameAs(maintenanceJdbc);
        assertThat(ReflectionTestUtils.getField(retentionJob, "jdbcTemplate")).isSameAs(maintenanceJdbc);
        String mainPoolName = ((HikariDataSource) ((TenantAwareDataSource) dataSource).getTargetDataSource())
                .getPoolName();
        assertThat(meterRegistry.getMeters()).anyMatch(meter ->
                meter.getId().getName().startsWith("hikaricp.connections")
                        && mainPoolName.equals(meter.getId().getTag("pool")));
        assertThat(healthEndpoint.healthForPath("db").getStatus()).isEqualTo(Status.UP);
    }

    private void assertUnscoped() {
        assertThat(workspaceSetting()).isEmpty();
        assertThat(projectSetting()).isEmpty();
        assertThat(systemSetting()).isEmpty();
    }

    private String workspaceSetting() {
        return jdbc.queryForObject("SELECT current_setting('app.workspace_id', true)", String.class);
    }

    private String projectSetting() {
        return jdbc.queryForObject("SELECT current_setting('app.project_id', true)", String.class);
    }

    private String systemSetting() {
        return jdbc.queryForObject("SELECT current_setting('app.system', true)", String.class);
    }
}
