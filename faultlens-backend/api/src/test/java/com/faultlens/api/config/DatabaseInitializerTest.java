package com.faultlens.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class DatabaseInitializerTest {
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(4);
    private final UserAccountRepository repository = mock(UserAccountRepository.class);

    DatabaseInitializerTest() {
        org.mockito.Mockito.when(repository.save(any())).thenAnswer(invocation -> {
            UserAccount user = invocation.getArgument(0);
            user.setId(1L);
            return user;
        });
    }

    @Test
    void createsAdminFromEnvPasswordAndRequiresChange() {
        when(repository.findByUsername("admin")).thenReturn(Optional.empty());

        DefaultWorkspaceMembership membership = mock(DefaultWorkspaceMembership.class);
        new DatabaseInitializer(repository, bcrypt, membership, "Env-Provided-Pass-1").run();

        UserAccount saved = captureSaved();
        assertThat(saved.getRole()).isEqualTo("ADMIN");
        assertThat(saved.isMustChangePassword()).isTrue();
        assertThat(bcrypt.matches("Env-Provided-Pass-1", saved.getPassword())).isTrue();
        assertThat(saved.isPlatformAdmin()).isTrue();
        verify(membership).addNewUser(1L, "ADMIN");
    }

    @Test
    void createsAdminWithGeneratedPasswordWhenEnvIsEmpty() {
        when(repository.findByUsername("admin")).thenReturn(Optional.empty());

        new DatabaseInitializer(repository, bcrypt, mock(DefaultWorkspaceMembership.class), "").run();

        UserAccount saved = captureSaved();
        assertThat(saved.isMustChangePassword()).isTrue();
        assertThat(DatabaseInitializer.KNOWN_DEFAULT_PASSWORDS)
                .noneMatch(candidate -> bcrypt.matches(candidate, saved.getPassword()));
    }

    @Test
    void resetsAdminStillUsingV6SeedHash() {
        UserAccount admin = admin(DatabaseInitializer.V6_SEED_HASH);
        when(repository.findByUsername("admin")).thenReturn(Optional.of(admin));

        new DatabaseInitializer(repository, bcrypt, mock(DefaultWorkspaceMembership.class), "Env-Provided-Pass-1").run();

        assertThat(admin.getPassword()).isNotEqualTo(DatabaseInitializer.V6_SEED_HASH);
        assertThat(bcrypt.matches("Env-Provided-Pass-1", admin.getPassword())).isTrue();
        assertThat(admin.isMustChangePassword()).isTrue();
        verify(repository).save(admin);
    }

    @Test
    void resetsAdminCreatedWithOldAdmin123Default() {
        UserAccount admin = admin(bcrypt.encode("admin123"));
        when(repository.findByUsername("admin")).thenReturn(Optional.of(admin));

        new DatabaseInitializer(repository, bcrypt, mock(DefaultWorkspaceMembership.class), "").run();

        assertThat(bcrypt.matches("admin123", admin.getPassword())).isFalse();
        assertThat(admin.isMustChangePassword()).isTrue();
    }

    @Test
    void leavesAdminWithCustomPasswordUntouched() {
        String customHash = bcrypt.encode("My-Own-Strong-Pass-9");
        UserAccount admin = admin(customHash);
        when(repository.findByUsername("admin")).thenReturn(Optional.of(admin));

        new DatabaseInitializer(repository, bcrypt, mock(DefaultWorkspaceMembership.class), "Env-Provided-Pass-1").run();

        assertThat(admin.getPassword()).isEqualTo(customHash);
        assertThat(admin.isMustChangePassword()).isFalse();
        verify(repository, never()).save(any());
    }

    @Test
    void leavesPasswordlessAdminUntouched() {
        UserAccount admin = admin(null);
        when(repository.findByUsername("admin")).thenReturn(Optional.of(admin));

        DatabaseInitializer initializer = new DatabaseInitializer(
                repository, bcrypt, mock(DefaultWorkspaceMembership.class), "Env-Provided-Pass-1");
        assertThat(initializer.usesKnownDefaultPassword(admin)).isFalse();
        initializer.run();

        assertThat(admin.getPassword()).isNull();
        assertThat(admin.isMustChangePassword()).isFalse();
        verify(repository, never()).save(any());
    }

    @Test
    void doesNotResurrectAdminWhenAnotherLivePlatformAdminExists() {
        when(repository.findByUsername("admin")).thenReturn(Optional.empty());
        when(repository.existsByPlatformAdminTrueAndDeletedAtIsNull()).thenReturn(true);

        DefaultWorkspaceMembership membership = mock(DefaultWorkspaceMembership.class);
        new DatabaseInitializer(repository, bcrypt, membership, "Env-Provided-Pass-1").run();

        verify(repository, never()).save(any());
        verify(membership, never()).addNewUser(any(Long.class), any());
    }

    @Test
    void rejectsWeakOrDefaultEnvPassword() {
        when(repository.findByUsername("admin")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> new DatabaseInitializer(repository, bcrypt, mock(DefaultWorkspaceMembership.class), "admin123").run())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DatabaseInitializer(repository, bcrypt, mock(DefaultWorkspaceMembership.class), "short").run())
                .isInstanceOf(IllegalStateException.class);
    }

    private UserAccount captureSaved() {
        ArgumentCaptor<UserAccount> captor = ArgumentCaptor.forClass(UserAccount.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    private static UserAccount admin(String hash) {
        return UserAccount.builder().username("admin").password(hash).role("ADMIN").build();
    }
}
