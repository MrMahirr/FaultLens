package com.faultlens.api.account;

import com.faultlens.api.security.RateLimitExceededException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis-backed hourly rate limits for self-registration and verification e-mails (P11 / 13).
 *
 * <ul>
 *   <li>10 registrations per hour per client IP bucket ({@code /32} for IPv4, {@code /64} prefix
 *       for IPv6) ({@code faultlens.auth.register-rate-limit-per-hour-per-ip});</li>
 *   <li>3 account e-mails per hour and 10 per day per e-mail address
 *       ({@code faultlens.auth.mail-rate-limit-per-hour-per-email} / {@code ...-per-day-per-email}).
 *       Both are spent before the username/e-mail branching, so the answer never depends on them.</li>
 *   <li>50 invitation mails per day per workspace and 5 per day per invited address, and 60 uses of an
 *       invitation link per hour per client IP ({@code faultlens.auth.invitation-rate-limit-...},
 *       P11 / 19).</li>
 * </ul>
 *
 * <p>Increment and TTL assignment execute atomically in a single Redis Lua script so a crash
 * between {@code INCR} and {@code EXPIRE} can never leave a permanent counter key without expiry.
 * E-mail addresses are pseudonymised with a peppered HMAC-SHA256 ({@link IdentityHasher}) before
 * being used as Redis keys, so no PII (and no dictionary-reversible hash) is stored in the keyspace.
 *
 * <p><strong>Fail-open policy:</strong> When Redis is unreachable or throws a runtime error,
 * requests are allowed and a warning is logged, matching {@code LoginAttemptLimiter} so a cache
 * outage does not disable authentication or registration availability.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthRateLimiter {
    static final String REGISTER_IP_PREFIX = "faultlens:auth-rate:register-ip:";
    static final String VERIFY_IP_PREFIX = "faultlens:auth-rate:verify-ip:";
    static final String FORGOT_IP_PREFIX = "faultlens:auth-rate:forgot-ip:";
    static final String RESET_IP_PREFIX = "faultlens:auth-rate:reset-ip:";
    static final String EMAIL_CONFIRM_IP_PREFIX = "faultlens:auth-rate:email-confirm-ip:";
    static final String OAUTH_AUTHORIZE_IP_PREFIX = "faultlens:auth-rate:oauth-authorize-ip:";
    static final String EMAIL_CHANGE_USER_PREFIX = "faultlens:auth-rate:email-change-user:";
    static final String MAIL_EMAIL_PREFIX = "faultlens:auth-rate:mail-email:";
    static final String MAIL_EMAIL_DAY_PREFIX = "faultlens:auth-rate:mail-email-day:";
    static final String STAFF_CREATE_ACTOR_PREFIX = "faultlens:auth-rate:staff-create-actor:";
    static final String STAFF_CREATE_WORKSPACE_PREFIX = "faultlens:auth-rate:staff-create-workspace:";
    static final String MEMBER_RESET_ACTOR_PREFIX = "faultlens:auth-rate:member-reset-actor:";
    static final String MEMBER_RESET_WORKSPACE_PREFIX = "faultlens:auth-rate:member-reset-workspace:";
    static final String INVITATION_WORKSPACE_DAY_PREFIX = "faultlens:auth-rate:invitation-workspace-day:";
    static final String INVITATION_EMAIL_DAY_PREFIX = "faultlens:auth-rate:invitation-email-day:";
    static final String INVITATION_IP_PREFIX = "faultlens:auth-rate:invitation-ip:";
    static final Duration WINDOW = Duration.ofHours(1);
    static final Duration DAY_WINDOW = Duration.ofDays(1);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ATOMIC_INCREMENT_WITH_TTL = new DefaultRedisScript<>(
            """
            local count = redis.call('INCR', KEYS[1])
            local ttl = redis.call('TTL', KEYS[1])
            if count == 1 or ttl == -1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                ttl = tonumber(ARGV[1])
            end
            return {count, ttl}
            """,
            List.class);

    /**
     * Counts one use on every key, or on none when one of them is at its limit ({@code ARGV[1]}: window,
     * then a limit per key). Answers the position of the first refusing key (0: counted) and its TTL.
     */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ATOMIC_INCREMENT_ALL_OR_NONE = new DefaultRedisScript<>(
            """
            for i, key in ipairs(KEYS) do
                if tonumber(redis.call('GET', key) or '0') >= tonumber(ARGV[i + 1]) then
                    local ttl = redis.call('TTL', key)
                    if ttl == -1 then
                        redis.call('EXPIRE', key, tonumber(ARGV[1]))
                        ttl = tonumber(ARGV[1])
                    end
                    return {i, ttl}
                end
            end
            for _, key in ipairs(KEYS) do
                if redis.call('INCR', key) == 1 or redis.call('TTL', key) == -1 then
                    redis.call('EXPIRE', key, tonumber(ARGV[1]))
                end
            end
            return {0, 0}
            """,
            List.class);

    /** One of several limits that count together, see {@link #enforceTogether}. */
    private record Budget(String key, long limit, String message) {
    }

    private final StringRedisTemplate redis;
    private final AuthProperties properties;
    private final IdentityHasher identityHasher;

    /**
     * Enforces the hourly per-IP limit for registration / resend endpoints (IPv4 {@code /32},
     * IPv6 {@code /64}).
     *
     * @throws RateLimitExceededException (429 + Retry-After) when exceeded
     */
    public void checkRegisterIp(String clientIp) {
        long limit = properties.getRegisterRateLimitPerHourPerIp();
        if (limit <= 0) {
            return;
        }
        String key = REGISTER_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp);
        enforce(key, limit, "Too many registration requests from this IP; try again later");
    }

    /**
     * Enforces the hourly per-IP limit of /verify-email (token guessing / password guessing
     * against a pending account; IPv4 /32, IPv6 /64).
     */
    public void checkVerifyIp(String clientIp) {
        long limit = properties.getVerifyRateLimitPerHourPerIp();
        if (limit <= 0) {
            return;
        }
        String key = VERIFY_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp);
        enforce(key, limit, "Too many verification attempts from this IP; try again later");
    }

    /**
     * Enforces the hourly per-IP limit of /forgot-password (IPv4 /32, IPv6 /64).
     */
    public void checkForgotPasswordIp(String clientIp) {
        long limit = properties.getForgotRateLimitPerHourPerIp();
        if (limit <= 0) {
            return;
        }
        String key = FORGOT_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp);
        enforce(key, limit, "Too many password reset requests from this IP; try again later");
    }

    /**
     * Enforces the hourly per-IP limit of /reset-password (IPv4 /32, IPv6 /64).
     */
    public void checkResetPasswordIp(String clientIp) {
        long limit = properties.getResetRateLimitPerHourPerIp();
        if (limit <= 0) {
            return;
        }
        String key = RESET_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp);
        enforce(key, limit, "Too many password reset attempts from this IP; try again later");
    }

    /**
     * Enforces the hourly per-IP limit of /email/verification (IPv4 /32, IPv6 /64).
     */
    public void checkEmailConfirmIp(String clientIp) {
        long limit = properties.getEmailConfirmRateLimitPerHourPerIp();
        if (limit <= 0) {
            return;
        }
        String key = EMAIL_CONFIRM_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp);
        enforce(key, limit, "Too many verification e-mail requests from this IP; try again later");
    }

    /**
     * Enforces the hourly per-account limit of e-mail change requests ({@code PUT /auth/profile}
     * with a new address), so a stolen session cannot use the account to mail arbitrary addresses.
     */
    public void checkEmailChangeForUser(long userId) {
        long limit = properties.getEmailChangeRateLimitPerHourPerUser();
        if (limit <= 0) {
            return;
        }
        enforce(EMAIL_CHANGE_USER_PREFIX + userId, limit, "Too many e-mail change requests; try again later");
    }

    /**
     * Enforces the hourly limits of staff account creation (P11 / 18): per workspace manager and per
     * workspace, so neither one manager nor all managers of a workspace together can mass-produce
     * accounts. Called after the caller was found to manage the workspace, so a stranger cannot use up
     * a workspace's budget.
     */
    public void checkStaffCreate(long workspaceId, long actorId) {
        String message = "Too many staff accounts created; try again later";
        enforceIfLimited(STAFF_CREATE_ACTOR_PREFIX + actorId, properties.getStaffCreateRateLimitPerHourPerActor(), message);
        enforceIfLimited(STAFF_CREATE_WORKSPACE_PREFIX + workspaceId,
                properties.getStaffCreateRateLimitPerHourPerWorkspace(), message);
    }

    /** As {@link #checkStaffCreate}, for the password resets of staff accounts. */
    public void checkMemberPasswordReset(long workspaceId, long actorId) {
        String message = "Too many password resets; try again later";
        enforceIfLimited(MEMBER_RESET_ACTOR_PREFIX + actorId,
                properties.getMemberPasswordResetRateLimitPerHourPerActor(), message);
        enforceIfLimited(MEMBER_RESET_WORKSPACE_PREFIX + workspaceId,
                properties.getMemberPasswordResetRateLimitPerHourPerWorkspace(), message);
    }

    /**
     * Enforces the daily limits of invitation mails (P11 / 19), for a new invitation and for one sent
     * again alike: per workspace and per invited address across all workspaces. The address has a counter
     * of its own, so invitations never use up the registration and reset mails of
     * {@link #checkMailForEmail}. Both count together or not at all: a workspace over its limit does not
     * use up an address, nor retrying a busy address the workspace. Called after the caller was found to
     * manage the workspace.
     */
    public void checkInvitationMail(long workspaceId, String email) {
        enforceTogether(DAY_WINDOW, List.of(
                new Budget(INVITATION_WORKSPACE_DAY_PREFIX + workspaceId,
                        properties.getInvitationRateLimitPerDayPerWorkspace(),
                        "Too many invitations sent by this workspace; try again later"),
                new Budget(INVITATION_EMAIL_DAY_PREFIX + identityHasher.pseudonym(email),
                        properties.getInvitationRateLimitPerDayPerEmail(),
                        "Too many invitations sent to this address; try again later")));
    }

    /**
     * Enforces the hourly per-IP limit that preview, accept and register of an invitation share (IPv4
     * /32, IPv6 /64).
     */
    public void checkInvitationIp(String clientIp) {
        enforceIfLimited(INVITATION_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp),
                properties.getInvitationRateLimitPerHourPerIp(),
                "Too many invitation requests from this IP; try again later");
    }

    /**
     * Enforces the hourly per-IP limit of /api/v1/auth/oauth2/authorize/** (IPv4 /32, IPv6 /64).
     */
    public void checkOAuthAuthorizeIp(String clientIp) {
        long limit = properties.getOauthAuthorizeRateLimitPerHourPerIp();
        if (limit <= 0) {
            return;
        }
        String key = OAUTH_AUTHORIZE_IP_PREFIX + ClientIpResolver.rateLimitBucket(clientIp);
        enforce(key, limit, "Too many OAuth sign-in requests from this IP; try again later");
    }

    /**
     * Enforces the hourly per-e-mail limit for outbound verification / already-registered e-mails.
     *
     * @throws RateLimitExceededException (429 + Retry-After) when exceeded
     */
    public void checkMailForEmail(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        String normalized = identityHasher.pseudonym(email);
        String message = "Too many verification e-mails requested for this address; try again later";
        long hourly = properties.getMailRateLimitPerHourPerEmail();
        if (hourly > 0) {
            enforce(MAIL_EMAIL_PREFIX + normalized, hourly, WINDOW, message);
        }
        long daily = properties.getMailRateLimitPerDayPerEmail();
        if (daily > 0) {
            enforce(MAIL_EMAIL_DAY_PREFIX + normalized, daily, DAY_WINDOW, message);
        }
    }

    private void enforceIfLimited(String key, long limit, String message) {
        if (limit > 0) {
            enforce(key, limit, message);
        }
    }

    /** Refuses when one of the budgets is spent, and then counts for none of them; a limit of 0 is off. */
    private void enforceTogether(Duration window, List<Budget> budgets) {
        List<Budget> limited = budgets.stream().filter(budget -> budget.limit() > 0).toList();
        if (limited.isEmpty()) {
            return;
        }
        Object[] arguments = Stream.concat(Stream.of(window.toSeconds()), limited.stream().map(Budget::limit))
                .map(String::valueOf).toArray();
        try {
            @SuppressWarnings("unchecked")
            List<Object> result = redis.execute(
                    ATOMIC_INCREMENT_ALL_OR_NONE, limited.stream().map(Budget::key).toList(), arguments);
            if (result == null || result.size() < 2) {
                return;
            }
            int refusing = (int) toLong(result.get(0), 0L);
            if (refusing > 0) {
                long ttl = toLong(result.get(1), window.toSeconds());
                throw new RateLimitExceededException(ttl > 0 ? ttl : window.toSeconds(),
                        limited.get(refusing - 1).message());
            }
        } catch (RateLimitExceededException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Auth rate limiting unavailable (Redis); failing open", ex);
        }
    }

    private void enforce(String key, long limit, String message) {
        enforce(key, limit, WINDOW, message);
    }

    private void enforce(String key, long limit, Duration window, String message) {
        try {
            @SuppressWarnings("unchecked")
            List<Object> result = redis.execute(
                    ATOMIC_INCREMENT_WITH_TTL,
                    List.of(key),
                    Long.toString(window.toSeconds()));
            if (result == null || result.size() < 2) {
                return;
            }
            long count = toLong(result.get(0), 0L);
            long ttl = toLong(result.get(1), window.toSeconds());
            if (count > limit) {
                long retryAfter = ttl > 0 ? ttl : window.toSeconds();
                throw new RateLimitExceededException(retryAfter, message);
            }
        } catch (RateLimitExceededException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Auth rate limiting unavailable (Redis); failing open", ex);
        }
    }

    private static long toLong(Object value, long fallback) {
        if (value instanceof Number num) {
            return num.longValue();
        }
        if (value instanceof String str) {
            try {
                return Long.parseLong(str);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
