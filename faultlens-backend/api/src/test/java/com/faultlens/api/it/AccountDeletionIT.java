package com.faultlens.api.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.faultlens.api.security.JwtService;
import com.faultlens.api.service.AccountGroupLocks;
import com.faultlens.common.tenant.TenantContext;
import com.faultlens.common.tenant.TenantScope;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deleting an account is an operation of the platform that reaches rows of several projects. The
 * database does not report rows that the application's role cannot see, so this checks what is left
 * in each table (P11 / 8).
 */
class AccountDeletionIT extends AbstractIntegrationTest {
    /** Where an account is stored with its id and its name. */
    private static final List<String[]> ACTORS = List.of(
            new String[] {"log_groups", "assignee", "assignee_user_id"},
            new String[] {"log_groups", "resolved_by", "resolved_by_user_id"},
            new String[] {"log_group_comments", "author", "author_user_id"},
            new String[] {"log_group_events", "actor", "actor_user_id"},
            new String[] {"alarm_rules", "created_by", "created_by_user_id"},
            new String[] {"api_keys", "created_by", "created_by_user_id"});

    private final JdbcTemplate owner = ownerJdbc();
    @Autowired
    private JwtService jwt;
    @Autowired
    private AccountGroupLocks locks;
    @Autowired
    private JdbcTemplate app;
    @Autowired
    private TransactionTemplate transaction;

    @Test
    void adminDeletionAnonymizesAccountScrubsStoredNamesAndSoftDeletesSoleWorkspace() {
        TenantFixture tenants = new TenantFixture(owner, jwt);
        try {
            TenantFixture.User leaving = tenants.user("VIEWER");
            long soleWorkspace = tenants.workspace();
            tenants.joinWorkspace(leaving, soleWorkspace, "OWNER");
            List<TenantScope> projects = List.of(tenants.project(tenants.workspace()), tenants.project(tenants.workspace()));
            for (TenantScope project : projects) {
                tenants.joinProject(leaving, project, "EDITOR");
                traces(project, leaving);
            }
            owner.update("insert into notification_settings (user_id, slack_enabled) values (?, false)", leaving.id());

            assertThat(exchange(HttpMethod.DELETE, "/api/v1/platform/users/" + leaving.id(), adminToken(), null).getStatusCode())
                    .isEqualTo(HttpStatus.NO_CONTENT);

            String anonymized = "deleted-" + leaving.id();
            assertThat(owner.queryForObject("select username from users where id = ? and deleted_at is not null",
                    String.class, leaving.id())).isEqualTo(anonymized);
            assertThat(owner.queryForObject("select email is null and password is null and not platform_admin "
                    + "and role = 'VIEWER' and managed_by_workspace_id is null from users where id = ?",
                    Boolean.class, leaving.id())).isTrue();
            assertThat(owner.queryForObject("select deleted_at is not null from workspaces where id = ?",
                    Boolean.class, soleWorkspace)).isTrue();
            for (String table : List.of("workspace_members where user_id", "project_members where user_id",
                    "notification_settings where user_id")) {
                assertThat(owner.queryForObject("select count(*) from " + table + " = ?", Long.class, leaving.id())).as(table).isZero();
            }
            for (String[] actor : ACTORS) {
                assertThat(owner.queryForList("select project_id from " + actor[0] + " where " + actor[1] + " = ? and " + actor[2]
                        + " = ?", Long.class, anonymized, leaving.id())).as(String.join(".", actor))
                        .containsExactlyInAnyOrderElementsOf(projects.stream().map(TenantScope::projectId).toList());
                assertThat(owner.queryForObject("select count(*) from " + actor[0] + " where " + actor[1] + " = ?",
                        Long.class, leaving.username())).as("former name in " + actor[0]).isZero();
            }
            owner.update("delete from workspaces where id = ?", soleWorkspace);
        } finally {
            tenants.cleanUp();
        }
    }

    /** Row locks are released when a transaction ends, so locking outside one would not protect the delete. */
    @Test
    void lockingGroupsRequiresAnActiveTransaction() {
        assertThatThrownBy(() -> locks.lockGroupsOf(1L))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    /** Only the locking query elevates app.system; the rest of the transaction stays in its normal scope. */
    @Test
    void lockingGroupsRestoresTheScopeImmediatelyWithinTheTransaction() {
        TenantFixture tenants = new TenantFixture(owner, jwt);
        try {
            TenantFixture.User leaving = tenants.user("VIEWER");
            TenantScope project = tenants.project(tenants.workspace());
            traces(project, leaving);

            transaction.executeWithoutResult(status -> {
                assertThat(app.queryForObject("select current_setting('app.system', true)", String.class)).isEmpty();
                assertThat(app.queryForObject("select count(*) from log_groups", Long.class)).isZero();

                locks.lockGroupsOf(leaving.id());

                assertThat(TenantContext.current()).isNull();
                assertThat(app.queryForObject("select current_setting('app.system', true)", String.class)).isEmpty();
                assertThat(app.queryForObject("select count(*) from log_groups", Long.class)).isZero();
            });
        } finally {
            tenants.cleanUp();
        }
    }

    private void traces(TenantScope project, TenantFixture.User user) {
        String ids = project.workspaceId() + ", " + project.projectId() + ", '" + user.username() + "', " + user.id();
        long group = owner.queryForObject("insert into log_groups (workspace_id, project_id, assignee, assignee_user_id, "
                + "resolved_by, resolved_by_user_id, fingerprint, first_message, severity) values (" + ids + ", '" + user.username() + "', "
                + user.id() + ", ?, 'deletion', 'INFO') returning id", Long.class, UUID.randomUUID().toString());
        owner.update("insert into log_group_comments (workspace_id, project_id, author, author_user_id, body, group_id) "
                + "values (" + ids + ", 'comment', ?)", group);
        owner.update("insert into log_group_events (workspace_id, project_id, actor, actor_user_id, type, group_id) "
                + "values (" + ids + ", 'COMMENTED', ?)", group);
        owner.update("insert into alarm_rules (workspace_id, project_id, created_by, created_by_user_id, name, type, severity) "
                + "values (" + ids + ", 'rule', 'NEW_GROUP', 'INFO')");
        owner.update("insert into api_keys (workspace_id, project_id, created_by, created_by_user_id, name, prefix, secret_hash, scopes) "
                + "values (" + ids + ", 'key', ?, 'hash', '')", UUID.randomUUID().toString().substring(0, 12));
    }
}
