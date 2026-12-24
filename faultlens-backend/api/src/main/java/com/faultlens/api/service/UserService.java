package com.faultlens.api.service;

import com.faultlens.api.account.AccountDeletionService;
import com.faultlens.api.account.EmailPolicy;
import com.faultlens.api.account.PasswordPolicy;
import com.faultlens.api.account.TemporaryPassword;
import com.faultlens.api.account.UserAccountConflicts;
import com.faultlens.api.account.UsernamePolicy;
import com.faultlens.api.dto.UserDtos.CreateUserRequest;
import com.faultlens.api.dto.UserDtos.UserResponse;
import com.faultlens.api.model.UserAccount;
import com.faultlens.api.repository.UserAccountRepository;
import com.faultlens.api.security.Roles;
import com.faultlens.api.workspace.DefaultWorkspaceMembership;
import com.faultlens.api.workspace.SuperOwners;
import com.faultlens.common.exception.ConflictException;
import com.faultlens.common.exception.FaultLensException;
import com.faultlens.common.exception.ResourceNotFoundException;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * User management for admins.
 *
 * <p>Guards against locking everyone out: an admin cannot delete or re-role themselves, and the
 * last admin can be neither demoted nor deleted. Accounts created or reset here must change their
 * password at the next login; a reset or deletion also ends the user's sessions (refresh tokens).
 * A role change takes effect at the user's next token refresh (within 15 minutes).
 *
 * <p>A platform role change of a staff account that a company workspace manages is refused with
 * {@code 409 ACCOUNT_MANAGED}: the account belongs to its company alone (P11 / 18).
 *
 * <p>A super owner's account ({@link SuperOwners}) is changed by nobody else: role change and password
 * reset are refused with {@code 403 SUPER_OWNER_PROTECTED}, and so is deletion.
 *
 * <p>Every write locks the default workspace first ({@code lockAndVerifyActingAdmin}) and then the
 * target account's row until it commits (the lock order of {@link DefaultWorkspaceMembership}), so a
 * full-row write can never bring back an account that was deleted meanwhile; a deleted account is
 * {@code 404 USER_NOT_FOUND}.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {
    private final UserAccountRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final DefaultWorkspaceMembership workspaceMembership;
    private final AccountDeletionService accountDeletion;
    private final TemporaryPassword temporaryPassword;
    private final SuperOwners superOwners;

    public List<UserResponse> list() {
        return repository.findAllByDeletedAtIsNullOrderByUsernameAsc().stream().map(UserService::toResponse).toList();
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
        UserAccount user = lockLive(id);
        if (user.getId().equals(actingUserId)) {
            throw new FaultLensException("You cannot change your own role", "CANNOT_CHANGE_OWN_ROLE");
        }
        superOwners.requireMayActOn(actingUserId, user.getId());
        requireNotManagedByACompany(user);
        if (Roles.ADMIN.equals(user.getRole()) && !Roles.ADMIN.equals(role)) {
            requireAnotherAdmin();
        }
        user.setRole(role);
        UserAccount saved = repository.saveAndFlush(user);
        workspaceMembership.updateRole(saved.getId(), role, actingUserId);
        return toResponse(saved);
    }

    /**
     * Sets a temporary password ({@link TemporaryPassword}). Like every way of taking an account back
     * it also drops a pending e-mail change and open deletion links, and ends all sessions fail-closed.
     */
    @Transactional
    public UserResponse resetPassword(Long id, String password, long actingUserId) {
        workspaceMembership.lockAndVerifyActingAdmin(actingUserId);
        UserAccount user = lockLive(id);
        superOwners.requireMayActOn(actingUserId, user.getId());
        return toResponse(temporaryPassword.apply(user, temporaryPassword.hash(password)));
    }

    /**
     * Deletes and anonymizes an account via {@link AccountDeletionService#deleteByAdmin}. Runs
     * outside the class-level read-only transaction so each retry attempt gets its own read-write
     * transaction.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void delete(Long id, long actingUserId) {
        accountDeletion.deleteByAdmin(id, actingUserId);
    }

    private void requireAnotherAdmin() {
        if (repository.countByRoleAndDeletedAtIsNull(Roles.ADMIN) <= 1) {
            throw new FaultLensException("At least one admin must remain", "LAST_ADMIN");
        }
    }

    /**
     * A staff account belongs to the company workspace that made it (P11 / 18): a platform role would put
     * it into the default workspace as well, so it is refused and nothing changes. Accounts that nobody
     * or the default workspace manages keep the legacy bridge.
     */
    private static void requireNotManagedByACompany(UserAccount user) {
        Long managedBy = user.getManagedByWorkspaceId();
        if (managedBy != null && managedBy != DefaultWorkspaceMembership.DEFAULT_WORKSPACE_ID) {
            throw new ConflictException("A staff account gets its role from the workspace that manages it",
                    "ACCOUNT_MANAGED");
        }
    }

    private static void requireValidRole(String role) {
        if (!Roles.isValid(role)) {
            throw new FaultLensException("Role must be ADMIN, EDITOR or VIEWER", "INVALID_ROLE");
        }
    }

    /** The live account under a row lock until the transaction ends; 404 when missing or deleted. */
    private UserAccount lockLive(Long id) {
        return repository.findByIdForUpdate(id)
                .filter(user -> !user.isDeleted())
                .orElseThrow(() -> new ResourceNotFoundException("User not found", "USER_NOT_FOUND"));
    }

    static UserResponse toResponse(UserAccount user) {
        return new UserResponse(user.getId(), user.getUsername(), user.getEmail(), user.getRole(),
                user.isMustChangePassword(), user.getCreatedAt());
    }
}
