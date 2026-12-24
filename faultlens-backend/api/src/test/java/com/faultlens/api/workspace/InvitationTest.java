package com.faultlens.api.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvitationTest {
    private static final Instant EXPIRY = Instant.parse("2026-01-08T00:00:00Z");
    private static final Instant BEFORE = EXPIRY.minusSeconds(1);

    @Test
    void isPendingUntilItsTimeIsOver() {
        Invitation invitation = invitation(true, null, false);
        assertThat(invitation.status(BEFORE)).isEqualTo(InvitationStatus.PENDING);
        assertThat(invitation.requireUsable(BEFORE)).isSameAs(invitation);
        assertThat(invitation.status(EXPIRY)).isEqualTo(InvitationStatus.EXPIRED);
        assertRefused(invitation, EXPIRY, "TOKEN_EXPIRED");
    }

    @Test
    void doesNotCountWithoutItsInviterEvenWhenItHasExpiredToo() {
        Invitation invitation = invitation(false, null, false);
        assertThat(invitation.status(BEFORE)).isEqualTo(InvitationStatus.INVITER_REMOVED);
        assertThat(invitation.status(EXPIRY)).isEqualTo(InvitationStatus.INVITER_REMOVED);
        assertRefused(invitation, BEFORE, "INVALID_TOKEN");
        assertRefused(invitation, EXPIRY, "INVALID_TOKEN");
    }

    @Test
    void isUsedUpByAcceptingOrRevoking() {
        Invitation accepted = invitation(true, 7L, false);
        assertRefused(accepted, BEFORE, "INVALID_TOKEN");
        assertRefused(accepted, EXPIRY, "INVALID_TOKEN");
        assertThat(accepted.wasAcceptedBy(7L)).isTrue();
        assertThat(accepted.wasAcceptedBy(8L)).isFalse();
        Invitation revoked = invitation(true, null, true);
        assertRefused(revoked, BEFORE, "INVALID_TOKEN");
        assertRefused(revoked, EXPIRY, "INVALID_TOKEN");
        assertThat(revoked.wasAcceptedBy(7L)).isFalse();
    }

    private static void assertRefused(Invitation invitation, Instant now, String code) {
        assertThatThrownBy(() -> invitation.requireUsable(now)).extracting("errorCode").isEqualTo(code);
    }

    private static Invitation invitation(boolean inviterManages, Long acceptedBy, boolean revoked) {
        return new Invitation(1L, 2L, "Acme", WorkspaceType.COMPANY, "a@corp.test", WorkspaceRole.MEMBER, List.of(), null,
                "boss", inviterManages, EXPIRY.minusSeconds(604_800), EXPIRY, acceptedBy, revoked);
    }
}
