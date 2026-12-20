package com.faultlens.api.workspace;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountCreator;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.dto.InvitationDtos.RegisterInvitedRequest;
import com.faultlens.api.dto.WorkspaceDtos.WorkspaceResponse;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.quota.QuotaService;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.workspace.WorkspaceCatalog.WorkspaceRow;
import com.faultlens.api.workspace.WorkspaceMembers.Membership;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** What InvitationIT cannot see through HTTP: the announced membership, and addresses no new account can have. */
class InvitationAcceptanceServiceTest {
    private static final long WS = 20L;
    private static final long USER = 7L;

    private final WorkspaceInvitations invitations = mock(WorkspaceInvitations.class);
    private final WorkspaceCatalog catalog = mock(WorkspaceCatalog.class);
    private final WorkspaceMembers members = mock(WorkspaceMembers.class);
    private final MembershipService memberships = mock(MembershipService.class);
    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final AccountCreator accounts = mock(AccountCreator.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private InvitationAcceptanceService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());
        service = new InvitationAcceptanceService(invitations, catalog, members, new ProjectRoleAssignments(members),
                memberships, mock(DefaultWorkspaceMembership.class), users, accounts, mock(AuthService.class),
                mock(AuthRateLimiter.class), new TransactionTemplate(transactions), events, mock(QuotaService.class));
        when(catalog.lockWorkspace(WS)).thenReturn(Optional.of(new WorkspaceRow("acme", "Acme", WorkspaceType.COMPANY)));
        when(memberships.workspaceOf(USER, WS)).thenReturn(Optional.of(mock(WorkspaceResponse.class)));
        when(invitations.findByToken("token")).thenReturn(Optional.of(invitation(null)));
    }

    @Test
    void announcesTheMembershipOfWhoeverAcceptsOnce() {
        signedInWith("kate@corp.test");

        service.accept(USER, "token", "203.0.113.5");

        verify(events).publishEvent(new MembershipChangedEvent(USER));

        // The second click changes nothing, so there is nothing to announce.
        when(invitations.findByToken("token")).thenReturn(Optional.of(invitation(USER)));
        when(members.membership(WS, USER)).thenReturn(Optional.of(new Membership(USER, WorkspaceRole.MEMBER, null)));
        service.accept(USER, "token", "203.0.113.5");
        verify(events).publishEvent(any(MembershipChangedEvent.class));
    }

    @Test
    void announcesTheMembershipOfWhoeverRegisters() {
        when(accounts.create(any(), any())).thenReturn(UserAccount.builder().id(USER).build());

        service.register(new RegisterInvitedRequest("token", "kate", "Some-Pass-1!", null), "203.0.113.5");

        verify(events).publishEvent(new MembershipChangedEvent(USER));
    }

    /** The Kelvin sign in lower case is a plain k: an address stored before V38 must not pass for the invited one. */
    @Test
    void anAddressThatOnlyFoldsToTheInvitedOneIsAnother() {
        signedInWith("\u212Aate@corp.test");

        assertThatThrownBy(() -> service.accept(USER, "token", "203.0.113.5"))
                .isInstanceOf(InvitationEmailMismatchException.class).hasMessageContaining("k***@corp.test");
        verify(members, never()).insert(anyLong(), eq(USER), any());
    }

    private void signedInWith(String email) {
        when(users.findByIdForUpdate(USER)).thenReturn(Optional.of(UserAccount.builder().id(USER).username("kate")
                .email(email).emailVerifiedAt(Instant.now()).activatedAt(Instant.now()).build()));
    }

    private static Invitation invitation(Long acceptedBy) {
        Instant now = Instant.now();
        return new Invitation(1L, WS, "Acme", WorkspaceType.COMPANY, "kate@corp.test", WorkspaceRole.MEMBER, List.of(),
                null, "boss", true, now, now.plusSeconds(3600), acceptedBy, false);
    }
}
