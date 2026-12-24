package com.faultlens.api.oauth;

import com.faultlens.api.account.AuthProperties;
import com.faultlens.api.account.EmailPolicy;
import com.faultlens.api.account.PendingAccountCleaner;
import com.faultlens.api.account.UsernamePolicy;
import com.faultlens.api.account.UsernameReservationStore;
import com.faultlens.api.mail.AccountMailer;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.security.Roles;
import com.faultlens.api.workspace.WorkspaceProvisioner;
import com.faultlens.api.workspace.WorkspaceType;
import com.faultlens.common.exception.FaultLensException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Resolves a verified Google OIDC identity against local FaultLens accounts and handles explicit
 * account linking (P11 / 15, design A5).
 *
 * <p>Every outcome executes inside a single database transaction serialized by PostgreSQL
 * transaction-scoped advisory locks on {@code oauth:google:<sub>} and {@code email:<normalized>}
 * (plus non-blocking {@code pg_try_advisory_xact_lock} on {@code username:<candidate>} during
 * account creation so lock order can never deadlock with {@code RegistrationService}'s
 * {@code username -> email} lock order). Never logs tokens, codes, states, or raw e-mail addresses.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GoogleAccountLinker {
    private static final int MAX_USERNAME_ATTEMPTS = 25;
    private static final int MAX_USERNAME_BASE_LENGTH = 40;

    private final UserIdentityRepository identityRepository;
    private final UserAccountRepository userRepository;
    private final PendingAccountCleaner pendingAccountCleaner;
    private final UsernameReservationStore usernameReservations;
    private final WorkspaceProvisioner workspaceProvisioner;
    private final AuthProperties authProperties;
    private final RefreshTokenStore refreshTokens;
    private final AccountMailer mailer;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SecureRandom random = new SecureRandom();

    /**
     * Resolves a Google sign-in / sign-up according to design A5 rules (applied in strict order).
     */
    public LinkResult resolve(OidcUser oidcUser) {
        String subject = oidcUser.getSubject();
        if (subject == null || subject.isBlank()) {
            return LinkResult.emailUnverified();
        }
        boolean emailVerified = Boolean.TRUE.equals(oidcUser.getEmailVerified());
        String rawEmail = oidcUser.getEmail();
        String hostedDomain = oidcUser.getClaimAsString("hd");
        String locale = normalizeGoogleLocale(oidcUser.getLocale());

        String normalizedEmail = null;
        if (emailVerified && rawEmail != null && !rawEmail.isBlank()) {
            try {
                normalizedEmail = EmailPolicy.normalizeRequired(rawEmail);
            } catch (FaultLensException ex) {
                // Keep email = null and continue so Rule 1 (existing Google sub) still signs in;
                // Rule 2 below rejects unlinked logins without a valid verified e-mail.
                normalizedEmail = null;
            }
        }
        final String email = normalizedEmail;

        try {
            return transaction.execute(status -> resolveInTransaction(status, subject, emailVerified, email, hostedDomain, locale));
        } catch (DataIntegrityViolationException ex) {
            // Concurrent callback race on (provider, subject): re-read and lock the winning identity row.
            return transaction.execute(status -> identityRepository
                    .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, subject)
                    .map(identity -> signInExistingIdentity(identity, status))
                    .orElseThrow(() -> ex));
        }
    }

    /**
     * Links a verified Google OIDC identity directly to an authenticated user (explicit link flow
     * initiated via {@code POST /api/v1/account/identities/google}).
     *
     * <p>Compares the user's current session epoch against {@code expectedEpoch} (captured when the
     * link intent was created) under the user's row lock: a recovery that ran in between bumped the
     * epoch and refuses the link like an expired intent; a Redis outage refuses fail-closed. On a
     * new explicit link, queues a post-commit notification to the account's verified e-mail address.
     */
    public LinkResult linkToUser(long userId, long expectedEpoch, OidcUser oidcUser) {
        String subject = oidcUser.getSubject();
        if (subject == null || subject.isBlank()) {
            return LinkResult.emailUnverified();
        }
        if (!Boolean.TRUE.equals(oidcUser.getEmailVerified())) {
            return LinkResult.emailUnverified();
        }
        String rawEmail = oidcUser.getEmail();
        if (rawEmail == null || rawEmail.isBlank()) {
            return LinkResult.emailUnverified();
        }
        String normalizedEmail;
        try {
            normalizedEmail = EmailPolicy.normalizeRequired(rawEmail);
        } catch (FaultLensException ex) {
            return LinkResult.emailUnverified();
        }

        try {
            return transaction.execute(status -> {
                advisoryLock("oauth:google:" + subject);
                UserAccount user = userRepository.findByIdForUpdate(userId).orElse(null);
                if (user == null || user.getActivatedAt() == null || user.isDeleted()) {
                    return LinkResult.accountDisabled();
                }
                if (user.getManagedByWorkspaceId() != null) {
                    return LinkResult.accountManaged();
                }

                OptionalLong currentEpoch = refreshTokens.readEpoch(userId);
                if (currentEpoch.isEmpty()) {
                    return LinkResult.unavailable();
                }
                if (currentEpoch.getAsLong() != expectedEpoch) {
                    return LinkResult.linkExpired();
                }

                Optional<UserIdentity> existingBySub = identityRepository
                        .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, subject);
                if (existingBySub.isPresent()) {
                    if (existingBySub.get().getUserId().equals(userId)) {
                        return LinkResult.linked(userId);
                    }
                    return LinkResult.identityInUse();
                }

                Optional<UserIdentity> existingForUser = identityRepository
                        .findByUserIdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE);
                if (existingForUser.isPresent()) {
                    return LinkResult.identityAlreadyLinked();
                }

                saveIdentity(userId, subject, normalizedEmail);
                if (user.getEmail() != null && !user.getEmail().isBlank() && user.getEmailVerifiedAt() != null) {
                    publishGoogleAccountLinkedSafely(
                            user.getEmail(),
                            user.getUsername(),
                            AccountMailer.maskEmail(normalizedEmail),
                            user.getLocale());
                }
                return LinkResult.linked(userId);
            });
        } catch (DataIntegrityViolationException ex) {
            Optional<UserIdentity> existingForUser = identityRepository
                    .findByUserIdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE);
            if (existingForUser.isPresent()) {
                return subject.equals(existingForUser.get().getSubject())
                        ? LinkResult.linked(userId)
                        : LinkResult.identityAlreadyLinked();
            }
            return LinkResult.identityInUse();
        }
    }

    private LinkResult resolveInTransaction(
            TransactionStatus status,
            String subject, boolean emailVerified, String email, String hostedDomain, String locale) {
        // Lock order: oauth subject first, then normalized email. Username locks during account
        // creation use pg_try_advisory_xact_lock so this path can never deadlock with
        // RegistrationService's (username -> email) lock order.
        advisoryLock("oauth:google:" + subject);
        if (email != null) {
            advisoryLock("email:" + email);
        }

        // Rule 1: existing Google identity signs in as that user (refuse disabled/deleted/managed).
        Optional<UserIdentity> existingIdentity = identityRepository
                .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, subject);
        if (existingIdentity.isPresent()) {
            return signInExistingIdentity(existingIdentity.get(), status);
        }

        // Rule 2: Google email_verified must be true and e-mail valid before matching or creating.
        if (!emailVerified || email == null) {
            return LinkResult.emailUnverified();
        }

        List<UserAccount> matches = userRepository.findAndLockByEmailOrLegacyUsername(email);
        UserAccount emailMatch = null;
        boolean hasLegacyUsernameMatch = false;
        for (UserAccount match : matches) {
            if (match.getEmail() != null && match.getEmail().equalsIgnoreCase(email)) {
                if (emailMatch == null) {
                    emailMatch = match;
                }
            } else if (match.getUsername() != null && match.getUsername().equalsIgnoreCase(email)) {
                hasLegacyUsernameMatch = true;
            }
        }

        // Legacy account whose USERNAME equals this e-mail (e.g. pre-V35 "x@gmail.com"):
        // never create a new account (which would hijack e-mail-first login resolution) and never auto-link.
        if (emailMatch == null && hasLegacyUsernameMatch) {
            return LinkResult.linkRequired();
        }

        if (emailMatch != null) {
            UserAccount existing = emailMatch;

            // Rule 4 (checked BEFORE Rule 3): workspace-managed accounts are NEVER linked or
            // signed into via Google, even when their email is verified and @gmail.com or hd-backed.
            if (existing.getManagedByWorkspaceId() != null) {
                return LinkResult.accountManaged();
            }

            // Rule 6: never-activated pending registration -> delete pending account (with username
            // reservation cleanup) and create a fresh Google-owned account. Check registration-enabled
            // before deleting anything so closed registration never destroys a pending row.
            if (existing.getActivatedAt() == null) {
                if (hasLegacyUsernameMatch) {
                    return LinkResult.linkRequired();
                }
                if (!authProperties.isRegistrationEnabled()) {
                    return LinkResult.registrationDisabled();
                }
                boolean deleted = pendingAccountCleaner.deletePendingAndReleaseUsername(
                        existing.getId(), existing.getUsername());
                if (deleted) {
                    return createNewAccount(status, subject, email, locale);
                }
                // Concurrently activated between read and delete: re-read and evaluate active rules.
                UserAccount reloaded = userRepository.findByEmailIgnoreCase(email).orElse(null);
                if (reloaded == null) {
                    return createNewAccount(status, subject, email, locale);
                }
                existing = reloaded;
                if (existing.getManagedByWorkspaceId() != null) {
                    return LinkResult.accountManaged();
                }
            }

            // Rule 3: activated account with verified email -> auto-link ONLY for @gmail.com,
            // @googlemail.com, or Google Workspace hosted domain (hd claim); otherwise require explicit linking.
            if (existing.getEmailVerifiedAt() != null) {
                boolean googleAuthoritative = email.endsWith("@gmail.com")
                        || email.endsWith("@googlemail.com")
                        || (hostedDomain != null && !hostedDomain.isBlank());
                if (googleAuthoritative
                        && identityRepository.findByUserIdAndProvider(
                                existing.getId(), UserIdentity.PROVIDER_GOOGLE).isEmpty()) {
                    OptionalLong epoch = refreshTokens.readEpoch(existing.getId());
                    if (epoch.isEmpty()) {
                        return LinkResult.unavailable();
                    }
                    saveIdentity(existing.getId(), subject, email);
                    return LinkResult.signedIn(existing.getId(), epoch.getAsLong());
                }
                return LinkResult.linkRequired();
            }

            // Rule 5: activated account with UNVERIFIED email -> NEVER take over (protects e.g.
            // seeded admin@faultlens.com).
            return LinkResult.linkRequired();
        }

        // Rule 7: no matching account -> create a new account if self-registration is enabled.
        if (!authProperties.isRegistrationEnabled()) {
            return LinkResult.registrationDisabled();
        }
        return createNewAccount(status, subject, email, locale);
    }

    /**
     * Locks the user row, re-verifies in PostgreSQL that the identity row was not just removed by a
     * concurrent recovery or unlink, checks account liveness, and captures the current session epoch
     * before the lock is released.
     */
    private LinkResult signInExistingIdentity(UserIdentity identity, TransactionStatus status) {
        UserAccount user = userRepository.findByIdForUpdate(identity.getUserId()).orElse(null);
        Boolean stillLinked = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM user_identities WHERE provider = ? AND subject = ? AND user_id = ?)",
                Boolean.class, identity.getProvider(), identity.getSubject(), identity.getUserId());
        if (!Boolean.TRUE.equals(stillLinked)) {
            return LinkResult.linkExpired();
        }
        if (user == null || user.getActivatedAt() == null || user.isDeleted()) {
            return LinkResult.accountDisabled();
        }
        if (user.getManagedByWorkspaceId() != null) {
            return LinkResult.accountManaged();
        }
        OptionalLong epoch = refreshTokens.readEpoch(user.getId());
        if (epoch.isEmpty()) {
            status.setRollbackOnly();
            return LinkResult.unavailable();
        }
        return LinkResult.signedIn(user.getId(), epoch.getAsLong());
    }

    private LinkResult createNewAccount(TransactionStatus status, String subject, String email, String locale) {
        Instant now = Instant.now();
        String username = allocateUsername(email);

        UserAccount user = UserAccount.builder()
                .username(username)
                .email(email)
                .password(null)
                .role(Roles.VIEWER)
                .platformAdmin(false)
                .mustChangePassword(false)
                .createdAt(now)
                .activatedAt(now)
                .emailVerifiedAt(now)
                .locale(locale)
                .managedByWorkspaceId(null)
                .build();
        UserAccount saved = userRepository.saveAndFlush(user);

        workspaceProvisioner.provisionForNewAccount(
                saved.getId(), saved.getUsername(), WorkspaceType.PERSONAL, saved.getUsername());
        saveIdentity(saved.getId(), subject, email);
        OptionalLong epoch = refreshTokens.readEpoch(saved.getId());
        if (epoch.isEmpty()) {
            status.setRollbackOnly();
            return LinkResult.unavailable();
        }
        return LinkResult.created(saved.getId(), epoch.getAsLong());
    }

    private void publishGoogleAccountLinkedSafely(
            String email, String username, String maskedGoogleEmail, String locale) {
        try {
            mailer.sendGoogleAccountLinked(email, username, maskedGoogleEmail, locale);
        } catch (RuntimeException ex) {
            log.error("Failed to queue Google account linked notification (recipient={}, error={})",
                    AccountMailer.maskEmail(email), ex.getClass().getSimpleName());
        }
    }

    private void saveIdentity(long userId, String subject, String email) {
        UserIdentity identity = UserIdentity.builder()
                .userId(userId)
                .provider(UserIdentity.PROVIDER_GOOGLE)
                .subject(subject)
                .email(email)
                .createdAt(Instant.now())
                .build();
        identityRepository.saveAndFlush(identity);
    }

    private String allocateUsername(String email) {
        String base = sanitizeLocalPart(email);
        if (UsernamePolicy.isValid(base) && tryClaimUsername(base, email)) {
            return base;
        }
        String prefix = base.length() > MAX_USERNAME_BASE_LENGTH
                ? base.substring(0, MAX_USERNAME_BASE_LENGTH)
                : base;
        for (int attempt = 0; attempt < MAX_USERNAME_ATTEMPTS; attempt++) {
            int digits = 1000 + random.nextInt(900000);
            String candidate = prefix + "-" + digits;
            if (UsernamePolicy.isValid(candidate) && tryClaimUsername(candidate, email)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not allocate a unique username for Google account");
    }

    /**
     * Takes the same {@code username:<candidate>} advisory lock that {@code RegistrationService}
     * uses (non-blocking {@code pg_try_advisory_xact_lock} so holding {@code email:<email>} can
     * never deadlock with {@code RegistrationService}'s {@code username -> email} lock order),
     * then verifies the username is neither in {@code users} nor reserved in Redis by another
     * e-mail.
     */
    private boolean tryClaimUsername(String candidate, String email) {
        if (!tryAdvisoryLock("username:" + candidate)) {
            return false;
        }
        if (userRepository.findByUsernameIgnoreCase(candidate).isPresent()) {
            return false;
        }
        return !usernameReservations.isReservedByOther(candidate, email);
    }

    static String sanitizeLocalPart(String email) {
        int at = email.indexOf('@');
        String local = (at > 0 ? email.substring(0, at) : email).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(local.length());
        for (int i = 0; i < local.length(); i++) {
            char c = local.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                sb.append(c);
            } else {
                sb.append('-');
            }
        }
        String sanitized = sb.toString().replaceAll("^[._-]+", "");
        // Names of deleted accounts are reserved, with any suffix: "deleted-x-1234" is refused too.
        if (sanitized.isEmpty() || sanitized.startsWith(UsernamePolicy.DELETED_PREFIX)) {
            return "user";
        }
        if (sanitized.length() > MAX_USERNAME_BASE_LENGTH) {
            sanitized = sanitized.substring(0, MAX_USERNAME_BASE_LENGTH);
        }
        return sanitized;
    }

    /**
     * Google's language hint when it is one the product has ("tr"/"en"); null otherwise, so the
     * instance language applies rather than a language nobody chose.
     */
    static String normalizeGoogleLocale(String rawLocale) {
        if (rawLocale == null || rawLocale.isBlank()) {
            return null;
        }
        String lower = rawLocale.trim().toLowerCase(Locale.ROOT);
        if ("tr".equals(lower) || lower.startsWith("tr-") || lower.startsWith("tr_")) {
            return "tr";
        }
        if ("en".equals(lower) || lower.startsWith("en-") || lower.startsWith("en_")) {
            return "en";
        }
        return null;
    }

    private void advisoryLock(String name) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))::text", String.class, name);
    }

    private boolean tryAdvisoryLock(String name) {
        Boolean acquired = jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtext(?))", Boolean.class, name);
        return Boolean.TRUE.equals(acquired);
    }
}
