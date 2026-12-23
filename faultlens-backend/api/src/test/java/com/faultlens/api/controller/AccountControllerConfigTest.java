package com.faultlens.api.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.faultlens.api.account.AccountPasswordLock;
import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.AuthRateLimiter;
import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.ClientIpResolver;
import com.faultlens.api.account.EmailChangeService;
import com.faultlens.api.account.EmailConfirmationService;
import com.faultlens.api.account.PasswordResetService;
import com.faultlens.api.account.PendingAccountCleaner;
import com.faultlens.api.account.PendingAccountPolicy;
import com.faultlens.api.account.RegistrationService;
import com.faultlens.api.account.UsernameReservationStore;
import com.faultlens.api.dto.AuthDtos.AuthConfigResponse;
import com.faultlens.api.exception.GlobalExceptionHandler;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshCookieFactory;
import com.faultlens.api.service.AuthService;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies {@code GET /api/v1/auth/config} exposes the configured workspace restore window
 * ({@code faultlens.workspaces.purge-after-days}) read-only as {@code workspace_restore_days}.
 */
class AccountControllerConfigTest {
    private static RegistrationService serviceWithRestoreDays(AuthProperties props, AccountMailer mailer, int days) {
        return new RegistrationService(
                props,
                mock(UserAccountRepository.class),
                mock(PasswordEncoder.class),
                mock(AuthTokenService.class),
                mock(AuthRateLimiter.class),
                mock(UsernameReservationStore.class),
                mock(PendingAccountPolicy.class),
                mock(PendingAccountCleaner.class),
                mailer,
                mock(WorkspaceProvisioner.class),
                mock(AuthService.class),
                mock(AccountPasswordLock.class),
                mock(JdbcTemplate.class),
                mock(TransactionTemplate.class),
                days);
    }

    @Test
    void configEndpointSerializesConfiguredWorkspaceRestoreDays() throws Exception {
        AuthProperties props = new AuthProperties();
        props.setRegistrationEnabled(true);
        props.setPasswordResetEnabled(false);
        AccountMailer mailer = mock(AccountMailer.class);
        when(mailer.isConfigured()).thenReturn(true);

        RegistrationService registrationService = serviceWithRestoreDays(props, mailer, 14);
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new AccountController(
                        registrationService,
                        mock(PasswordResetService.class),
                        mock(EmailConfirmationService.class),
                        mock(EmailChangeService.class),
                        new ClientIpResolver(props),
                        new RefreshCookieFactory(true, Duration.ofDays(7))))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mockMvc.perform(get("/api/v1/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.registration_enabled").value(true))
                .andExpect(jsonPath("$.data.google_enabled").value(false))
                .andExpect(jsonPath("$.data.password_reset_enabled").value(false))
                .andExpect(jsonPath("$.data.workspace_restore_days").value(14));
    }

    @Test
    void negativeRestoreDaysAreClampedToZero() {
        AuthProperties props = new AuthProperties();
        AccountMailer mailer = mock(AccountMailer.class);
        RegistrationService registrationService = serviceWithRestoreDays(props, mailer, -5);

        AuthConfigResponse response = registrationService.config();
        assertThat(response.workspaceRestoreDays()).isZero();
    }
}
