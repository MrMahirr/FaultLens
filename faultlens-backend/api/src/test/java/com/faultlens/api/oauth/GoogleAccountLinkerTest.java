package com.faultlens.api.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.PendingAccountCleaner;
import com.faultlens.api.account.UsernamePolicy;
import com.faultlens.api.account.UsernameReservationStore;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.oauth.LinkResult.Outcome;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import com.faultlens.api.workspace.WorkspaceType;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit tests for all Google OIDC account linking and provisioning rules (P11 / 15, design A5).
 */
class GoogleAccountLinkerTest {
    private UserIdentityRepository identityRepository;
    private UserAccountRepository userRepository;
    private PendingAccountCleaner pendingCleaner;
    private UsernameReservationStore usernameReservations;
    private WorkspaceProvisioner workspaceProvisioner;
    private AuthProperties authProperties;
    private RefreshTokenStore refreshTokens;
    private AccountMailer mailer;
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private GoogleAccountLinker linker;
    private AtomicLong nextUserId;

    @BeforeEach
    void setUp() {
        identityRepository = mock(UserIdentityRepository.class);
        userRepository = mock(UserAccountRepository.class);
        pendingCleaner = mock(PendingAccountCleaner.class);
        usernameReservations = mock(UsernameReservationStore.class);
        workspaceProvisioner = mock(WorkspaceProvisioner.class);
        authProperties = new AuthProperties();
        authProperties.setRegistrationEnabled(true);
        refreshTokens = mock(RefreshTokenStore.class);
        mailer = mock(AccountMailer.class);
        jdbc = mock(JdbcTemplate.class);
        transaction = new ImmediateTransactionTemplate();
        nextUserId = new AtomicLong(100L);

        when(refreshTokens.readEpoch(anyLong())).thenReturn(OptionalLong.of(0L));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any())).thenReturn(Boolean.TRUE);
        when(jdbc.queryForObject(contains("FROM user_identities"), eq(Boolean.class), any(), any(), any()))
                .thenReturn(Boolean.TRUE);
        when(userRepository.findAndLockByEmailOrLegacyUsername(anyString())).thenReturn(List.of());
        when(userRepository.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> {
            UserAccount u = inv.getArgument(0);
            if (u.getId() == null) {
                u.setId(nextUserId.incrementAndGet());
            }
            return u;
        });
        when(identityRepository.saveAndFlush(any(UserIdentity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(usernameReservations.isReservedByOther(anyString(), anyString())).thenReturn(false);

        linker = new GoogleAccountLinker(
                identityRepository,
                userRepository,
                pendingCleaner,
                usernameReservations,
                workspaceProvisioner,
                authProperties,
                refreshTokens,
                mailer,
                jdbc,
                transaction);
    }

    @Test
    void aLocalPartThatLooksLikeADeletedAccountBecomesAPlainUsername() {
        // Every suffixed candidate would keep the reserved prefix, so the base itself must change.
        assertThat(GoogleAccountLinker.sanitizeLocalPart("deleted-7@gmail.com")).isEqualTo("user");
        assertThat(GoogleAccountLinker.sanitizeLocalPart("Deleted-Bob@gmail.com")).isEqualTo("user");
        assertThat(GoogleAccountLinker.sanitizeLocalPart("undeleted-bob@gmail.com")).isEqualTo("undeleted-bob");
    }

    @Test
    void existingIdentitySignsIn() {
        UserIdentity identity = UserIdentity.builder()
                .id(1L)
                .userId(42L)
                .provider("google")
                .subject("sub-existing")
                .email("alice@gmail.com")
                .build();
        UserAccount user = activatedUser(42L, "alice", "alice@gmail.com", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-existing"))
                .thenReturn(Optional.of(identity));
        when(userRepository.findByIdForUpdate(42L)).thenReturn(Optional.of(user));

        LinkResult result = linker.resolve(oidcUser("sub-existing", "alice@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.SIGNED_IN);
        assertThat(result.userId()).isEqualTo(42L);
        verify(identityRepository, never()).saveAndFlush(any());
        verify(workspaceProvisioner, never()).provisionForNewAccount(anyLong(), anyString(), any(), anyString());
    }

    @Test
    void existingIdentityStillSignsInWhenEmailFailsEmailPolicy() {
        // L1: e-mail normalization failure must not block Rule 1 (existing sub sign-in).
        UserIdentity identity = UserIdentity.builder()
                .id(3L)
                .userId(43L)
                .provider("google")
                .subject("sub-nonascii")
                .email("alice@gmail.com")
                .build();
        UserAccount user = activatedUser(43L, "alice43", "alice@gmail.com", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-nonascii"))
                .thenReturn(Optional.of(identity));
        when(userRepository.findByIdForUpdate(43L)).thenReturn(Optional.of(user));

        LinkResult result = linker.resolve(oidcUser("sub-nonascii", "üser@example.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.SIGNED_IN);
        assertThat(result.userId()).isEqualTo(43L);
        verify(userRepository, never()).findAndLockByEmailOrLegacyUsername(anyString());
    }

    @Test
    void unlinkedAccountWithInvalidPolicyEmailIsRejected() {
        // L1: when Rule 1 does not match and e-mail fails EmailPolicy, reject cleanly (never create).
        when(identityRepository.findByProviderAndSubject("google", "sub-badmail"))
                .thenReturn(Optional.empty());

        LinkResult result = linker.resolve(oidcUser("sub-badmail", "üser@example.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.EMAIL_UNVERIFIED);
        assertThat(result.userId()).isNull();
        verify(userRepository, never()).findAndLockByEmailOrLegacyUsername(anyString());
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    void disabledOrDeletedAccountForExistingIdentityIsRefused() {
        UserIdentity identity = UserIdentity.builder()
                .id(2L)
                .userId(99L)
                .provider("google")
                .subject("sub-disabled")
                .email("gone@gmail.com")
                .build();
        when(identityRepository.findByProviderAndSubject("google", "sub-disabled"))
                .thenReturn(Optional.of(identity));
        when(userRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

        LinkResult deletedResult = linker.resolve(oidcUser("sub-disabled", "gone@gmail.com", true, null, "en"));
        assertThat(deletedResult.outcome()).isEqualTo(Outcome.ACCOUNT_DISABLED);
        assertThat(deletedResult.userId()).isNull();

        UserAccount inactive = UserAccount.builder()
                .id(99L)
                .username("inactive")
                .email("gone@gmail.com")
                .activatedAt(null)
                .build();
        when(userRepository.findByIdForUpdate(99L)).thenReturn(Optional.of(inactive));

        LinkResult inactiveResult = linker.resolve(oidcUser("sub-disabled", "gone@gmail.com", true, null, "en"));
        assertThat(inactiveResult.outcome()).isEqualTo(Outcome.ACCOUNT_DISABLED);
        assertThat(inactiveResult.userId()).isNull();
    }

    @Test
    void unverifiedGoogleEmailIsRefused() {
        when(identityRepository.findByProviderAndSubject("google", "sub-unverified"))
                .thenReturn(Optional.empty());

        LinkResult result = linker.resolve(oidcUser("sub-unverified", "user@gmail.com", false, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.EMAIL_UNVERIFIED);
        assertThat(result.userId()).isNull();
        verify(userRepository, never()).findAndLockByEmailOrLegacyUsername(anyString());
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    void gmailAddressIsLinked() {
        UserAccount existing = activatedUser(10L, "alice", "alice@gmail.com", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-gmail")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("alice@gmail.com")).thenReturn(List.of(existing));
        when(identityRepository.findByUserIdAndProvider(10L, "google")).thenReturn(Optional.empty());

        LinkResult result = linker.resolve(oidcUser("sub-gmail", "Alice@Gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.SIGNED_IN);
        assertThat(result.userId()).isEqualTo(10L);
        ArgumentCaptor<UserIdentity> saved = ArgumentCaptor.forClass(UserIdentity.class);
        verify(identityRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(10L);
        assertThat(saved.getValue().getProvider()).isEqualTo("google");
        assertThat(saved.getValue().getSubject()).isEqualTo("sub-gmail");
        assertThat(saved.getValue().getEmail()).isEqualTo("alice@gmail.com");
    }

    @Test
    void googlemailAddressIsLinked() {
        UserAccount existing = activatedUser(14L, "dave", "dave@googlemail.com", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-googlemail")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("dave@googlemail.com")).thenReturn(List.of(existing));
        when(identityRepository.findByUserIdAndProvider(14L, "google")).thenReturn(Optional.empty());

        LinkResult result = linker.resolve(oidcUser("sub-googlemail", "Dave@GoogleMail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.SIGNED_IN);
        assertThat(result.userId()).isEqualTo(14L);
        verify(identityRepository).saveAndFlush(any(UserIdentity.class));
    }

    @Test
    void hostedDomainIsLinked() {
        UserAccount existing = activatedUser(11L, "bob", "bob@acme.com", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-hd")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("bob@acme.com")).thenReturn(List.of(existing));
        when(identityRepository.findByUserIdAndProvider(11L, "google")).thenReturn(Optional.empty());

        LinkResult result = linker.resolve(oidcUser("sub-hd", "bob@acme.com", true, "acme.com", "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.SIGNED_IN);
        assertThat(result.userId()).isEqualTo(11L);
        verify(identityRepository).saveAndFlush(any(UserIdentity.class));
    }

    @Test
    void nonGmailAddressWithoutHdIsNotLinkedAutomatically() {
        UserAccount existing = activatedUser(12L, "carol", "carol@custom-domain.org", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-custom")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("carol@custom-domain.org")).thenReturn(List.of(existing));

        LinkResult result = linker.resolve(oidcUser("sub-custom", "carol@custom-domain.org", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.LINK_REQUIRED);
        assertThat(result.userId()).isNull();
        verify(identityRepository, never()).saveAndFlush(any());
    }

    @Test
    void legacyAccountWithEmailAsUsernameRequiresLinkAndNeverCreates() {
        // M1: legacy account whose username equals the Google e-mail (email column null/different)
        // must return LINK_REQUIRED and never create a competing account.
        UserAccount legacy = activatedUser(15L, "legacy.user@gmail.com", null, null, null);
        when(identityRepository.findByProviderAndSubject("google", "sub-legacy")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("legacy.user@gmail.com")).thenReturn(List.of(legacy));

        LinkResult result = linker.resolve(oidcUser("sub-legacy", "legacy.user@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.LINK_REQUIRED);
        assertThat(result.userId()).isNull();
        verify(userRepository, never()).saveAndFlush(any());
        verify(identityRepository, never()).saveAndFlush(any());
        verify(workspaceProvisioner, never()).provisionForNewAccount(anyLong(), anyString(), any(), anyString());
    }

    @Test
    void managedAccountIsRefused() {
        // Even with verified @gmail.com (and hd), a workspace-managed account must NEVER be linked or signed into.
        UserAccount managed = activatedUser(13L, "staff", "staff@gmail.com", Instant.now(), 5L);
        when(identityRepository.findByProviderAndSubject("google", "sub-managed")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("staff@gmail.com")).thenReturn(List.of(managed));

        LinkResult result = linker.resolve(oidcUser("sub-managed", "staff@gmail.com", true, "acme.com", "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.ACCOUNT_MANAGED);
        assertThat(result.userId()).isNull();
        verify(identityRepository, never()).saveAndFlush(any());
    }

    @Test
    void adminWithUnverifiedEmailIsNeverTakenOver() {
        // Seeded admin: activated_at != null, email_verified_at == null, managed_by_workspace_id == null.
        UserAccount admin = activatedUser(1L, "admin", "admin@faultlens.com", null, null);
        admin.setPlatformAdmin(true);
        admin.setRole("ADMIN");
        when(identityRepository.findByProviderAndSubject("google", "sub-attacker")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("admin@faultlens.com")).thenReturn(List.of(admin));

        LinkResult result = linker.resolve(oidcUser("sub-attacker", "admin@faultlens.com", true, "faultlens.com", "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.LINK_REQUIRED);
        assertThat(result.userId()).isNull();
        verify(identityRepository, never()).saveAndFlush(any());
        verify(pendingCleaner, never()).deletePendingAndReleaseUsername(anyLong(), anyString());
    }

    @Test
    void abandonedRegistrationIsReplaced() {
        UserAccount pending = UserAccount.builder()
                .id(55L)
                .username("squatted-name")
                .email("real.owner@gmail.com")
                .password("$2a$10$hash")
                .role("VIEWER")
                .createdAt(Instant.now().minusSeconds(600))
                .activatedAt(null)
                .emailVerifiedAt(null)
                .locale("tr")
                .managedByWorkspaceId(null)
                .build();
        when(identityRepository.findByProviderAndSubject("google", "sub-owner")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("real.owner@gmail.com")).thenReturn(List.of(pending));
        when(pendingCleaner.deletePendingAndReleaseUsername(55L, "squatted-name")).thenReturn(true);
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());

        LinkResult result = linker.resolve(oidcUser("sub-owner", "real.owner@gmail.com", true, null, "tr"));

        assertThat(result.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(result.userId()).isNotNull();
        verify(pendingCleaner).deletePendingAndReleaseUsername(55L, "squatted-name");
        ArgumentCaptor<UserAccount> savedUser = ArgumentCaptor.forClass(UserAccount.class);
        verify(userRepository).saveAndFlush(savedUser.capture());
        assertThat(savedUser.getValue().getPassword()).isNull();
        assertThat(savedUser.getValue().getActivatedAt()).isNotNull();
        assertThat(savedUser.getValue().getEmailVerifiedAt()).isNotNull();
        assertThat(savedUser.getValue().getLocale()).isEqualTo("tr");
        assertThat(UsernamePolicy.isValid(savedUser.getValue().getUsername())).isTrue();
        verify(workspaceProvisioner).provisionForNewAccount(
                eq(savedUser.getValue().getId()),
                eq(savedUser.getValue().getUsername()),
                eq(WorkspaceType.PERSONAL),
                eq(savedUser.getValue().getUsername()));
        verify(identityRepository).saveAndFlush(any(UserIdentity.class));
    }

    @Test
    void googleLanguageHintIsKeptOnlyForLanguagesTheProductHas() {
        assertThat(GoogleAccountLinker.normalizeGoogleLocale("tr")).isEqualTo("tr");
        assertThat(GoogleAccountLinker.normalizeGoogleLocale("TR-tr")).isEqualTo("tr");
        assertThat(GoogleAccountLinker.normalizeGoogleLocale("en")).isEqualTo("en");
        assertThat(GoogleAccountLinker.normalizeGoogleLocale("en_GB")).isEqualTo("en");
        assertThat(GoogleAccountLinker.normalizeGoogleLocale("fr")).isNull();
        assertThat(GoogleAccountLinker.normalizeGoogleLocale("  ")).isNull();
        assertThat(GoogleAccountLinker.normalizeGoogleLocale(null)).isNull();
    }

    @Test
    void newUserIsCreatedWithValidUsernameAndTakesUsernameAdvisoryLock() {
        when(identityRepository.findByProviderAndSubject("google", "sub-new")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("admin@example.com")).thenReturn(List.of());
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());

        // Local part "admin" is reserved, and locale "fr" (a language the product lacks) is not stored.
        LinkResult result = linker.resolve(oidcUser("sub-new", "Admin@Example.com", true, null, "fr"));

        assertThat(result.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(result.userId()).isNotNull();
        ArgumentCaptor<UserAccount> savedUser = ArgumentCaptor.forClass(UserAccount.class);
        verify(userRepository).saveAndFlush(savedUser.capture());
        UserAccount created = savedUser.getValue();
        assertThat(created.getEmail()).isEqualTo("admin@example.com");
        assertThat(created.getPassword()).isNull();
        assertThat(created.getActivatedAt()).isNotNull();
        assertThat(created.getEmailVerifiedAt()).isNotNull();
        assertThat(created.getLocale()).isNull();
        assertThat(created.getUsername()).isNotEqualTo("admin");
        assertThat(UsernamePolicy.isValid(created.getUsername())).isTrue();
        verify(jdbc).queryForObject(
                eq("SELECT pg_try_advisory_xact_lock(hashtext(?))"),
                eq(Boolean.class),
                eq("username:" + created.getUsername()));
        verify(userRepository, never()).findByEmailIgnoreCase(anyString());
        verify(workspaceProvisioner).provisionForNewAccount(
                eq(created.getId()), eq(created.getUsername()), eq(WorkspaceType.PERSONAL), eq(created.getUsername()));
        ArgumentCaptor<UserIdentity> savedIdentity = ArgumentCaptor.forClass(UserIdentity.class);
        verify(identityRepository).saveAndFlush(savedIdentity.capture());
        assertThat(savedIdentity.getValue().getSubject()).isEqualTo("sub-new");
        assertThat(savedIdentity.getValue().getEmail()).isEqualTo("admin@example.com");
    }

    @Test
    void createNewAccountSkipsContendedUsernameAdvisoryLock() {
        when(identityRepository.findByProviderAndSubject("google", "sub-contended")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("alice@gmail.com")).thenReturn(List.of());
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("username:alice"))).thenReturn(Boolean.FALSE);

        LinkResult result = linker.resolve(oidcUser("sub-contended", "alice@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.CREATED);
        ArgumentCaptor<UserAccount> savedUser = ArgumentCaptor.forClass(UserAccount.class);
        verify(userRepository).saveAndFlush(savedUser.capture());
        assertThat(savedUser.getValue().getUsername()).startsWith("alice-");
    }

    @Test
    void noNewAccountWhenRegistrationDisabled() {
        authProperties.setRegistrationEnabled(false);
        when(identityRepository.findByProviderAndSubject("google", "sub-closed")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("new@gmail.com")).thenReturn(List.of());

        LinkResult result = linker.resolve(oidcUser("sub-closed", "new@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.REGISTRATION_DISABLED);
        assertThat(result.userId()).isNull();
        verify(userRepository, never()).saveAndFlush(any());
        verify(identityRepository, never()).saveAndFlush(any());
        verify(workspaceProvisioner, never()).provisionForNewAccount(anyLong(), anyString(), any(), anyString());
    }

    @Test
    void abandonedRegistrationIsNotDeletedWhenRegistrationDisabled() {
        authProperties.setRegistrationEnabled(false);
        UserAccount pending = UserAccount.builder()
                .id(56L)
                .username("pending-u")
                .email("pending@gmail.com")
                .activatedAt(null)
                .build();
        when(identityRepository.findByProviderAndSubject("google", "sub-closed-pending")).thenReturn(Optional.empty());
        when(userRepository.findAndLockByEmailOrLegacyUsername("pending@gmail.com")).thenReturn(List.of(pending));

        LinkResult result = linker.resolve(oidcUser("sub-closed-pending", "pending@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.REGISTRATION_DISABLED);
        verify(pendingCleaner, never()).deletePendingAndReleaseUsername(anyLong(), anyString());
    }

    @Test
    void linkToUserReturnsIdentityAlreadyLinkedWhenUserHasDifferentGoogleIdentity() {
        UserAccount user = activatedUser(20L, "erin", "erin@example.org", Instant.now(), null);
        UserIdentity existingGoogle = UserIdentity.builder()
                .id(7L)
                .userId(20L)
                .provider("google")
                .subject("sub-original")
                .email("erin@gmail.com")
                .build();
        when(userRepository.findByIdForUpdate(20L)).thenReturn(Optional.of(user));
        when(identityRepository.findByProviderAndSubject("google", "sub-different")).thenReturn(Optional.empty());
        when(identityRepository.findByUserIdAndProvider(20L, "google")).thenReturn(Optional.of(existingGoogle));

        LinkResult result = linker.linkToUser(20L, 0L, oidcUser("sub-different", "erin2@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.IDENTITY_ALREADY_LINKED);
        assertThat(result.userId()).isNull();
        verify(identityRepository, never()).saveAndFlush(any());
        verify(mailer, never()).sendGoogleAccountLinked(any(), any(), any(), any());
    }

    @Test
    void linkToUserRefusesChangedEpochAndRedisOutageAndSendsMailOnlyToVerifiedAddress() {
        UserAccount verified = activatedUser(21L, "alice", "alice@example.org", Instant.now(), null);
        when(userRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(verified));
        when(identityRepository.findByProviderAndSubject("google", "sub-new-link")).thenReturn(Optional.empty());
        when(identityRepository.findByUserIdAndProvider(21L, "google")).thenReturn(Optional.empty());

        // Recovery bumped session epoch from 0 to 1 -> refused like an expired intent.
        when(refreshTokens.readEpoch(21L)).thenReturn(OptionalLong.of(1L));
        LinkResult stale = linker.linkToUser(21L, 0L, oidcUser("sub-new-link", "other@gmail.com", true, null, "en"));
        assertThat(stale.outcome()).isEqualTo(Outcome.LINK_EXPIRED);
        assertThat(OAuthErrorCodes.mapOutcomeError(stale.outcome())).isEqualTo(OAuthErrorCodes.OAUTH_FAILED);
        verify(identityRepository, never()).saveAndFlush(any());
        verify(mailer, never()).sendGoogleAccountLinked(any(), any(), any(), any());

        // Redis unavailable -> refused fail-closed.
        when(refreshTokens.readEpoch(21L)).thenReturn(OptionalLong.empty());
        LinkResult down = linker.linkToUser(21L, 0L, oidcUser("sub-new-link", "other@gmail.com", true, null, "en"));
        assertThat(down.outcome()).isEqualTo(Outcome.UNAVAILABLE);
        assertThat(OAuthErrorCodes.mapOutcomeError(down.outcome())).isEqualTo(OAuthErrorCodes.OAUTH_UNAVAILABLE);
        verify(identityRepository, never()).saveAndFlush(any());

        // Matching epoch -> saves identity and notifies verified address with masked Google e-mail.
        when(refreshTokens.readEpoch(21L)).thenReturn(OptionalLong.of(1L));
        LinkResult linked = linker.linkToUser(21L, 1L, oidcUser("sub-new-link", "other@gmail.com", true, null, "en"));
        assertThat(linked.outcome()).isEqualTo(Outcome.LINKED);
        verify(identityRepository).saveAndFlush(any(UserIdentity.class));
        verify(mailer).sendGoogleAccountLinked("alice@example.org", "alice", "o***@g***.com", "en");

        // Unverified account e-mail -> still links, but sends no mail.
        UserAccount unverified = activatedUser(22L, "bob", "bob@example.org", null, null);
        when(userRepository.findByIdForUpdate(22L)).thenReturn(Optional.of(unverified));
        when(identityRepository.findByProviderAndSubject("google", "sub-unver")).thenReturn(Optional.empty());
        when(identityRepository.findByUserIdAndProvider(22L, "google")).thenReturn(Optional.empty());
        when(refreshTokens.readEpoch(22L)).thenReturn(OptionalLong.of(0L));

        LinkResult linkedUnver = linker.linkToUser(22L, 0L, oidcUser("sub-unver", "bob2@gmail.com", true, null, "en"));
        assertThat(linkedUnver.outcome()).isEqualTo(Outcome.LINKED);
        verify(mailer, never()).sendGoogleAccountLinked(eq("bob@example.org"), any(), any(), any());
    }

    @Test
    void existingIdentitySignInRefusesWhenRecoveryRemovedIdentityBeforeUserRowLock() {
        UserIdentity identity = UserIdentity.builder()
                .id(5L)
                .userId(42L)
                .provider("google")
                .subject("sub-raced")
                .email("intruder@gmail.com")
                .build();
        UserAccount user = activatedUser(42L, "alice", "alice@example.org", Instant.now(), null);
        when(identityRepository.findByProviderAndSubject("google", "sub-raced")).thenReturn(Optional.of(identity));
        when(userRepository.findByIdForUpdate(42L)).thenReturn(Optional.of(user));
        when(jdbc.queryForObject(contains("FROM user_identities"), eq(Boolean.class), eq("google"), eq("sub-raced"), eq(42L)))
                .thenReturn(Boolean.FALSE);

        LinkResult result = linker.resolve(oidcUser("sub-raced", "intruder@gmail.com", true, null, "en"));

        assertThat(result.outcome()).isEqualTo(Outcome.LINK_EXPIRED);
        assertThat(result.userId()).isNull();
    }

    private static UserAccount activatedUser(
            Long id, String username, String email, Instant emailVerifiedAt, Long managedByWorkspaceId) {
        return UserAccount.builder()
                .id(id)
                .username(username)
                .email(email)
                .password("$2a$10$hash")
                .role("VIEWER")
                .createdAt(Instant.now().minusSeconds(3600))
                .activatedAt(Instant.now().minusSeconds(3600))
                .emailVerifiedAt(emailVerifiedAt)
                .locale("en")
                .managedByWorkspaceId(managedByWorkspaceId)
                .build();
    }

    private static OidcUser oidcUser(String sub, String email, boolean emailVerified, String hd, String locale) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", sub);
        if (email != null) {
            claims.put("email", email);
        }
        claims.put("email_verified", emailVerified);
        if (hd != null) {
            claims.put("hd", hd);
        }
        if (locale != null) {
            claims.put("locale", locale);
        }
        OidcIdToken idToken = new OidcIdToken(
                "fake-id-token", Instant.now(), Instant.now().plusSeconds(300), claims);
        return new DefaultOidcUser(List.of(), idToken);
    }

    private static final class ImmediateTransactionTemplate extends TransactionTemplate {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(mock(TransactionStatus.class));
        }
    }
}
