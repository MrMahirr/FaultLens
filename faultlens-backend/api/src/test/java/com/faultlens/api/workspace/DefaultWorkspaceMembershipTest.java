package com.faultlens.api.workspace;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

class DefaultWorkspaceMembershipTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final DefaultWorkspaceMembership membership = new DefaultWorkspaceMembership(jdbc, events);

    @Test
    void announcesTheActingAdminWhenTheyBecomeTheDefaultWorkspaceOwner() {
        when(jdbc.update(contains("SET role = ?"), eq("ADMIN"), eq(1L), eq(3L), eq("OWNER"))).thenReturn(1);

        membership.transferOwnershipIfNeeded(3L, 1L);

        verify(events).publishEvent(new MembershipChangedEvent(1L));
    }

    @Test
    void announcesNothingWhenTheUserWasNotTheDefaultWorkspaceOwner() {
        when(jdbc.update(contains("SET role = ?"), eq("ADMIN"), eq(1L), eq(3L), eq("OWNER"))).thenReturn(0);

        membership.transferOwnershipIfNeeded(3L, 1L);

        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void refusesToWriteMembershipsWhenTheDefaultWorkspaceIsDeleted() {
        when(jdbc.queryForList(contains("deleted_at IS NULL FOR UPDATE"), eq(Long.class), eq(1L))).thenReturn(List.of());

        assertThatThrownBy(() -> membership.addNewUser(5L, "VIEWER"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("default workspace");
        assertThatThrownBy(() -> membership.updateRole(5L, "EDITOR", 1L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> membership.lockAndVerifyActingAdmin(1L)).isInstanceOf(IllegalStateException.class);
        verify(jdbc, never()).update(anyString(), (Object[]) any());
    }
}
