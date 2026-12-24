package com.faultlens.api.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.account.AccountPasswordLock;
import com.faultlens.api.account.AccountPasswordLock.CheckResult;
import com.faultlens.api.account.AccountPasswordLock.Status;
import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.exception.ServiceUnavailableException;
import com.faultlens.api.exception.UnauthorizedException;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.service.AuthService;
import com.faultlens.common.exception.ConflictException;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AccountIdentityServiceTest {
    private UserAccountRepository userRepository;
    private UserIdentityRepository identityRepository;
    private AuthService authService;
    private AuthProperties authProperties;
    private OAuthLinkIntentStore linkIntentStore;
    private AccountPasswordLock passwordLock;
    private RefreshTokenStore refreshTokens;
    private AccountIdentityService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserAccountRepository.class);
        identityRepository = mock(UserIdentityRepository.class);
        authService = mock(AuthService.class);
        authProperties = new AuthProperties();
        authProperties.setGoogleClientId("client-id");
        authProperties.setGoogleClientSecret("client-secret");
        authProperties.setApiPublicUrl("https://api.example.test");
        linkIntentStore = mock(OAuthLinkIntentStore.class);
        passwordLock = mock(AccountPasswordLock.class);
        refreshTokens = mock(RefreshTokenStore.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenAnswer(inv -> new SimpleTransactionStatus());
        service = new AccountIdentityService(
                userRepository,
                identityRepository,
                authService,
                authProperties,
                linkIntentStore,
                passwordLock,
                refreshTokens,
                new TransactionTemplate(txManager));
    }

    @Test
    void startGoogleLinkLocksReverifiesHashReadsEpochUnderLockAndCreatesIntent() {
        UserAccount user = liveUser(42L, "old-hash");
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));
        when(identityRepository.findByUserIdAndProvider(42L, UserIdentity.PROVIDER_GOOGLE))
                .thenReturn(Optional.empty());
        when(authService.verifyCurrentPassword(user, "secret")).thenReturn(true);
        when(passwordLock.lockAndVerifyHash(42L, "old-hash")).thenReturn(new CheckResult(Status.MATCHED, user));
        when(refreshTokens.readEpoch(42L)).thenReturn(OptionalLong.of(3L));
        when(linkIntentStore.create(42L, 3L)).thenReturn("raw-intent");
        when(linkIntentStore.buildCookie("raw-intent")).thenReturn("fl_oauth_link=raw-intent");

        AccountIdentityService.LinkStart started = service.startGoogleLink(42L, "secret");

        assertThat(started.linkCookie()).isEqualTo("fl_oauth_link=raw-intent");
        assertThat(started.response().authorizeUrl())
                .isEqualTo("https://api.example.test/api/v1/auth/oauth2/authorize/google?mode=link");
        var order = inOrder(authService, passwordLock, refreshTokens, linkIntentStore);
        order.verify(authService).verifyCurrentPassword(user, "secret");
        order.verify(passwordLock).lockAndVerifyHash(42L, "old-hash");
        order.verify(refreshTokens).readEpoch(42L);
        order.verify(linkIntentStore).create(42L, 3L);
    }

    @Test
    void startGoogleLinkRefusesWith401WithoutIntentWhenPasswordHashChangedDuringBcrypt() {
        UserAccount user = liveUser(42L, "old-hash");
        UserAccount resetUser = liveUser(42L, "new-hash");
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));
        when(identityRepository.findByUserIdAndProvider(42L, UserIdentity.PROVIDER_GOOGLE))
                .thenReturn(Optional.empty());
        when(authService.verifyCurrentPassword(user, "old-pass")).thenReturn(true);
        when(passwordLock.lockAndVerifyHash(42L, "old-hash"))
                .thenReturn(new CheckResult(Status.PASSWORD_CHANGED, resetUser));

        assertThatThrownBy(() -> service.startGoogleLink(42L, "old-pass"))
                .isInstanceOf(UnauthorizedException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CREDENTIALS");
        verify(refreshTokens, never()).readEpoch(anyLong());
        verify(linkIntentStore, never()).create(anyLong(), anyLong());
    }

    @Test
    void startGoogleLinkFailsClosedWhenEpochCannotBeReadUnderLock() {
        UserAccount user = liveUser(42L, "old-hash");
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));
        when(identityRepository.findByUserIdAndProvider(42L, UserIdentity.PROVIDER_GOOGLE))
                .thenReturn(Optional.empty());
        when(authService.verifyCurrentPassword(user, "secret")).thenReturn(true);
        when(passwordLock.lockAndVerifyHash(42L, "old-hash")).thenReturn(new CheckResult(Status.MATCHED, user));
        when(refreshTokens.readEpoch(42L)).thenReturn(OptionalLong.empty());

        assertThatThrownBy(() -> service.startGoogleLink(42L, "secret"))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasFieldOrPropertyWithValue("errorCode", OAuthErrorCodes.OAUTH_UNAVAILABLE);
        verify(linkIntentStore, never()).create(anyLong(), anyLong());
    }

    @Test
    void startGoogleLinkRechecksLivenessActivationAndManagementUnderLock() {
        UserAccount user = liveUser(42L, "hash");
        when(userRepository.findById(42L)).thenReturn(Optional.of(user));
        when(identityRepository.findByUserIdAndProvider(42L, UserIdentity.PROVIDER_GOOGLE))
                .thenReturn(Optional.empty());
        when(authService.verifyCurrentPassword(user, "secret")).thenReturn(true);

        when(passwordLock.lockAndVerifyHash(42L, "hash"))
                .thenReturn(new CheckResult(Status.DELETED, user));
        assertThatThrownBy(() -> service.startGoogleLink(42L, "secret"))
                .isInstanceOf(BadCredentialsException.class);

        UserAccount unactivated = UserAccount.builder().id(42L).username("alice").password("hash")
                .activatedAt(null).build();
        when(passwordLock.lockAndVerifyHash(42L, "hash"))
                .thenReturn(new CheckResult(Status.MATCHED, unactivated));
        assertThatThrownBy(() -> service.startGoogleLink(42L, "secret"))
                .isInstanceOf(UnauthorizedException.class)
                .hasFieldOrPropertyWithValue("errorCode", "INVALID_CREDENTIALS");

        UserAccount managed = liveUser(42L, "hash");
        managed.setManagedByWorkspaceId(5L);
        when(passwordLock.lockAndVerifyHash(42L, "hash"))
                .thenReturn(new CheckResult(Status.MATCHED, managed));
        assertThatThrownBy(() -> service.startGoogleLink(42L, "secret"))
                .isInstanceOf(ConflictException.class)
                .hasFieldOrPropertyWithValue("errorCode", "ACCOUNT_MANAGED");

        verify(linkIntentStore, never()).create(anyLong(), anyLong());
    }

    private static UserAccount liveUser(long id, String hash) {
        return UserAccount.builder()
                .id(id)
                .username("alice")
                .email("alice@example.test")
                .password(hash)
                .role("VIEWER")
                .activatedAt(Instant.now())
                .build();
    }
}
