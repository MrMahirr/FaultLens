package com.faultlens.api.service;

import com.faultlens.api.account.AuthTokenService;
import com.faultlens.api.account.AuthTokenService.TokenType;
import com.faultlens.api.account.EmailPolicy;
import com.faultlens.api.account.PasswordPolicy;
import com.faultlens.api.account.UserAccountConflicts;
import com.faultlens.api.account.UsernamePolicy;
import com.faultlens.api.dto.UserDtos.CreateUserRequest;
import com.faultlens.api.dto.UserDtos.UserResponse;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.RefreshTokenStore;
import com.faultlens.api.security.Roles;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.MembershipService;
import com.faultlens.api.workspace.SoleOwnerException;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * User management for admins.
 *
 * <p>Guards against locking everyone out: an admin cannot delete or re-role themselves, and the
 * last admin can be neither demoted nor deleted. Accounts created or reset here must change their
 * password at the next login; a reset or deletion also ends the user's sessions (refresh tokens).
 * A role change takes effect at the user's next token refresh (within 15 minutes).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {
    private final UserAccountRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenStore refreshTokens;
    private final DefaultWorkspaceMembership workspaceMembership;
    private final AccountGroupLocks groupLocks;
    private final MembershipService memberships;
    private final AuthTokenService tokenService;

    public List<UserResponse> list() {
        return repository.findAllByOrderByUsernameAsc().stream().map(UserService::toResponse).toList();
    }

    @Transactional
    public UserResponse create(CreateUserRequest request, long actingUserId) {
        requireValidRole(request.role());
        workspaceMembership.lockAndVerifyActingAdmin(actingUserId);
        String username = UsernamePolicy.normalizeAndValidate(request.username());
        PasswordPolicy.validate(request.password());
        String email = EmailPolicy.normalize(request.email());
        if (repository.findByUsernameIgnoreCase(username).isPresent()
                || repository.findByEmailIgnoreCase(username).isPresent()) {
            throw new ConflictException("Username is already taken", "USERNAME_TAKEN");
        }
        if (email != null && (repository.findByEmailIgnoreCase(email).isPresent()
                || repository.findByUsernameIgnoreCase(email).isPresent())) {
            throw new ConflictException("Email is already in use", "EMAIL_TAKEN");
        }
        boolean admin = Roles.ADMIN.equals(request.role());
        Instant now = Instant.now();
        UserAccount user = UserAccount.builder()
                .username(username)
                .email(email)
                .role(request.role())
                .platformAdmin(admin)
                .password(passwordEncoder.encode(request.password()))
                .mustChangePassword(true)
                .createdAt(now)
                .activatedAt(now)
                .managedByWorkspaceId(admin ? null : DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID)
                .build();
        UserAccount saved;
        try {
            saved = repository.saveAndFlush(user);
        } catch (DataIntegrityViolationException ex) {
            ConflictException conflict = UserAccountConflicts.toConflict(ex).orElse(null);
            if (conflict != null) {
                throw conflict;
            }
            throw ex;
        }
        workspaceMembership.addNewUser(saved.getId(), saved.getRole());
        return toResponse(saved);
    }

    @Transactional
    public UserResponse changeRole(Long id, String role, long actingUserId) {
        requireValidRole(role);
        workspaceMembership.lockAndVerifyActingAdmin(actingUserId);
        UserAccount user = find(id);
        if (user.getId().equals(actingUserId)) {
            throw new FaultLensException("You cannot change your own role", "CANNOT_CHANGE_OWN_ROLE");
        }
        if (Roles.ADMIN.equals(user.getRole()) && !Roles.ADMIN.equals(role)) {
            requireAnotherAdmin();
        }
        user.setRole(role);
        UserAccount saved = repository.saveAndFlush(user);
        workspaceMembership.updateRole(saved.getId(), role, actingUserId);
        return toResponse(saved);
    }

    @Transactional
    public UserResponse resetPassword(Long id, String password, long actingUserId) {
        workspaceMembership.lockAndVerifyActingAdmin(actingUserId);
        UserAccount user = find(id);
        PasswordPolicy.validate(password);
        user.setPassword(passwordEncoder.encode(password));
        user.setMustChangePassword(true);
        UserAccount saved = repository.save(user);
        tokenService.burnOpenTokens(saved.getId(), TokenType.PASSWORD_RESET);
        refreshTokens.revokeAllStrict(saved.getId());
        return toResponse(saved);
    }

    /**
     * Deletes an account in normal scope; only {@link AccountGroupLocks#lockGroupsOf} elevates to
     * system scope for the single query that locks the user's groups across all projects before the
     * {@code ON DELETE SET NULL} cascade runs.
     */
    @Transactional
    public void delete(Long id, long actingUserId) {
        workspaceMembership.lockAndVerifyActingAdmin(actingUserId);
        UserAccount user = find(id);
        if (user.getId().equals(actingUserId)) {
            throw new FaultLensException("You cannot delete your own account", "CANNOT_DELETE_SELF");
        }
        if (Roles.ADMIN.equals(user.getRole())) {
            requireAnotherAdmin();
        }
        // Whoever acts as this user (creating a workspace) takes turns with the deletion.
        workspaceMembership.lockUser(user.getId());
        List<String> soleOwned = memberships.soleOwnedWorkspaces(user.getId());
        if (!soleOwned.isEmpty()) {
            throw new SoleOwnerException(soleOwned);
        }
        workspaceMembership.remove(user.getId(), actingUserId);
        groupLocks.lockGroupsOf(user.getId());
        repository.delete(user);
        refreshTokens.revokeAll(user.getId());
    }

    private void requireAnotherAdmin() {
        if (repository.countByRole(Roles.ADMIN) <= 1) {
            throw new FaultLensException("At least one admin must remain", "LAST_ADMIN");
        }
    }

    private static void requireValidRole(String role) {
        if (!Roles.isValid(role)) {
            throw new FaultLensException("Role must be ADMIN, EDITOR or VIEWER", "INVALID_ROLE");
        }
    }

    private UserAccount find(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found", "USER_NOT_FOUND"));
    }

    static UserResponse toResponse(UserAccount user) {
        return new UserResponse(user.getId(), user.getUsername(), user.getEmail(), user.getRole(),
                user.isMustChangePassword(), user.getCreatedAt());
    }
}
