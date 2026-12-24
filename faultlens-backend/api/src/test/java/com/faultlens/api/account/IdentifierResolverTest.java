package com.faultlens.api.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IdentifierResolverTest {
    private final UserAccountRepository users = mock(UserAccountRepository.class);
    private final IdentifierResolver resolver = new IdentifierResolver(users);

    @Test
    void returnsEmptyForNullOrBlankIdentifier() {
        assertThat(resolver.resolve(null)).isEmpty();
        assertThat(resolver.resolve("")).isEmpty();
        assertThat(resolver.resolve("   ")).isEmpty();
        verifyNoInteractions(users);
    }

    @Test
    void looksUpUsernameWhenIdentifierHasNoAtSign() {
        UserAccount user = UserAccount.builder().id(1L).username("alice").build();
        when(users.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(user));

        assertThat(resolver.resolve("  alice  ")).contains(user);
        verify(users).findByUsernameIgnoreCase("alice");
        verify(users, never()).findByEmailIgnoreCase("alice");
    }

    @Test
    void looksUpEmailFirstWhenIdentifierContainsAtSign() {
        UserAccount user = UserAccount.builder().id(2L).username("alice").email("alice@example.com").build();
        when(users.findByEmailIgnoreCase("ALICE@EXAMPLE.COM")).thenReturn(Optional.of(user));

        assertThat(resolver.resolve(" ALICE@EXAMPLE.COM ")).contains(user);
        verify(users).findByEmailIgnoreCase("ALICE@EXAMPLE.COM");
        verify(users, never()).findByUsernameIgnoreCase("ALICE@EXAMPLE.COM");
    }

    @Test
    void fallsBackToUsernameWhenAtIdentifierHasNoMatchingEmail() {
        UserAccount legacy = UserAccount.builder().id(3L).username("legacy@corp.local").build();
        when(users.findByEmailIgnoreCase("legacy@corp.local")).thenReturn(Optional.empty());
        when(users.findByUsernameIgnoreCase("legacy@corp.local")).thenReturn(Optional.of(legacy));

        assertThat(resolver.resolve("legacy@corp.local")).contains(legacy);
        verify(users).findByEmailIgnoreCase("legacy@corp.local");
        verify(users).findByUsernameIgnoreCase("legacy@corp.local");
    }

    @Test
    void nonAsciiAtIdentifiersNeverReachTheEmailLookup() {
        assertThat(resolver.resolve("victim@gma\u0130l.com")).isEmpty();
        verify(users, never()).findByEmailIgnoreCase("victim@gma\u0130l.com");
        verify(users).findByUsernameIgnoreCase("victim@gma\u0130l.com");
    }
}
