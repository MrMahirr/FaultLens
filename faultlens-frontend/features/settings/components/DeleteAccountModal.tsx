"use client";

import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { AlertTriangle, CheckCircle2, Info, Trash2 } from "lucide-react";
import { Modal } from "@/shared/components/ui/Modal";
import { Input } from "@/shared/components/ui/Input";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useDeleteAccountMutation } from "@/features/auth/api/useAccount";
import { clearLocalSession } from "@/features/auth/lib/localSession";
import { getApiErrorCode, getApiErrorMessage, getApiRetryAfterSeconds } from "@/shared/api/errors";
import { navigateTo } from "@/shared/lib/navigation";
import {
  getBlockingWorkspaces,
  type BlockingWorkspace,
} from "@/features/settings/lib/workspaceDetails";
import { BlockingWorkspaceList } from "./BlockingWorkspaceList";

interface DeleteAccountModalProps {
  isOpen: boolean;
  onClose: () => void;
  username: string;
  hasPassword: boolean;
}

/**
 * Multi-step confirmation modal for self-service account deletion:
 * - Always requires typing the exact username.
 * - Requires current password when `hasPassword` is true (204 → clear session → `/?notice=account_deleted`).
 * - Passwordless accounts post without password (202 → e-mail confirmation sent state).
 * - Handles 409 `OWNERSHIP_TRANSFER_REQUIRED` (lists blocking workspaces with links to settings),
 *   409 `DEFAULT_WORKSPACE_OWNER` / `LAST_PLATFORM_ADMIN` (one explanation each), 403
 *   `ACCOUNT_MANAGED`, 403 `SUPER_OWNER_PROTECTED`, and 401 `INVALID_CREDENTIALS` (field error, never logs out).
 */
export function DeleteAccountModal({
  isOpen,
  onClose,
  username,
  hasPassword,
}: DeleteAccountModalProps) {
  const t = useTranslations("settings.account.dangerZone.modal");
  const tCommon = useTranslations("common");
  const queryClient = useQueryClient();
  const deleteMutation = useDeleteAccountMutation();
  const cancelRef = useRef<HTMLButtonElement>(null);

  const [typedUsername, setTypedUsername] = useState("");
  const [password, setPassword] = useState("");
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [bannerError, setBannerError] = useState<string | null>(null);
  const [blockingWorkspaces, setBlockingWorkspaces] = useState<BlockingWorkspace[]>([]);
  const [ownershipBlocked, setOwnershipBlocked] = useState(false);
  const [confirmationSent, setConfirmationSent] = useState(false);

  // The submit button that held focus disappears with the form: hand focus to the Close button
  // of the confirmation message instead of dropping it on the page behind the dialog.
  useEffect(() => {
    if (confirmationSent) cancelRef.current?.focus();
  }, [confirmationSent]);

  const busy = deleteMutation.isPending;
  const usernameMatches = username.length > 0 && typedUsername.trim() === username;
  const canSubmit = usernameMatches && (!hasPassword || password.length > 0) && !busy;

  const resetAndClose = () => {
    if (busy) return;
    setTypedUsername("");
    setPassword("");
    setPasswordError(null);
    setBannerError(null);
    setBlockingWorkspaces([]);
    setOwnershipBlocked(false);
    setConfirmationSent(false);
    onClose();
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!canSubmit) return;
    setPasswordError(null);
    setBannerError(null);
    setBlockingWorkspaces([]);
    setOwnershipBlocked(false);

    try {
      const outcome = await deleteMutation.mutateAsync(hasPassword ? { password } : {});
      if (outcome === "confirmation_sent") {
        setConfirmationSent(true);
        return;
      }
      clearLocalSession(queryClient);
      navigateTo("/?notice=account_deleted");
    } catch (err) {
      const code = getApiErrorCode(err);
      const retryAfter = getApiRetryAfterSeconds(err);
      if (code === "INVALID_CREDENTIALS" || code === "INVALID_CURRENT_PASSWORD") {
        setPasswordError(t("wrongPassword"));
      } else if (code === "OWNERSHIP_TRANSFER_REQUIRED") {
        setBlockingWorkspaces(getBlockingWorkspaces(err));
        setOwnershipBlocked(true);
      } else if (code === "DEFAULT_WORKSPACE_OWNER") {
        setBannerError(t("defaultWorkspaceOwner"));
      } else if (code === "LAST_PLATFORM_ADMIN") {
        setBannerError(t("lastPlatformAdmin"));
      } else if (code === "SUPER_OWNER_PROTECTED") {
        setBannerError(t("superOwnerProtected"));
      } else if (code === "ACCOUNT_MANAGED") {
        setBannerError(t("managed"));
      } else if (code === "LOGIN_LOCKED" || code === "RATE_LIMITED") {
        setBannerError(
          retryAfter !== undefined ? t("lockedRetryAfter", { seconds: retryAfter }) : t("locked"),
        );
      } else if (code === "EMAIL_NOT_VERIFIED") {
        setBannerError(t("emailNotVerified"));
      } else if (code === "EMAIL_VERIFICATION_DISABLED") {
        setBannerError(t("emailDisabled"));
      } else {
        setBannerError(getApiErrorMessage(err, t("failed")));
      }
    }
  };

  return (
    <Modal
      isOpen={isOpen}
      onClose={resetAndClose}
      title={confirmationSent ? t("confirmationSentTitle") : t("title")}
      description={confirmationSent ? undefined : t("description")}
      size="md"
      role="alertdialog"
      initialFocus={cancelRef}
      closeOnBackdrop={!busy}
      closeOnEsc={!busy}
      footer={
        confirmationSent ? (
          <Button ref={cancelRef} variant="primary" onClick={resetAndClose}>
            {tCommon("close")}
          </Button>
        ) : (
          <>
            <Button ref={cancelRef} variant="secondary" onClick={resetAndClose} disabled={busy}>
              {tCommon("cancel")}
            </Button>
            <Button
              type="submit"
              form="delete-account-form"
              variant="danger"
              solid
              loading={busy}
              disabled={!canSubmit}
              icon={<Trash2 size={14} aria-hidden="true" />}
            >
              {hasPassword ? t("confirmButton") : t("confirmPasswordlessButton")}
            </Button>
          </>
        )
      }
    >
      {confirmationSent ? (
        <div className="banner c-ok" role="status" aria-live="polite">
          <CheckCircle2 size={15} aria-hidden="true" />
          <p className="small">{t("confirmationSentDescription")}</p>
        </div>
      ) : (
        <form
          id="delete-account-form"
          onSubmit={(e) => void handleSubmit(e)}
          className="stack gap-4"
        >
          <Input
            label={t("usernameLabel", { username })}
            placeholder={t("usernamePlaceholder", { username })}
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            required
            value={typedUsername}
            onChange={(e) => setTypedUsername(e.target.value)}
          />

          {hasPassword ? (
            <PasswordInput
              label={t("passwordLabel")}
              autoComplete="current-password"
              required
              value={password}
              error={passwordError ?? undefined}
              onChange={(e) => {
                setPassword(e.target.value);
                setPasswordError(null);
              }}
            />
          ) : (
            <div className="banner c-info">
              <Info size={14} aria-hidden="true" />
              <p className="xs t2">{t("passwordlessNote")}</p>
            </div>
          )}

          {ownershipBlocked && (
            <div className="banner c-warn" role="alert">
              <AlertTriangle size={14} aria-hidden="true" />
              <div className="stack gap-2 flex-1 min-w-0">
                <p className="small font-medium">{t("ownershipRequiredTitle")}</p>
                <p className="xs t2">{t("ownershipRequiredDescription")}</p>
                {blockingWorkspaces.length > 0 && (
                  <BlockingWorkspaceList
                    workspaces={blockingWorkspaces}
                    onNavigate={resetAndClose}
                  />
                )}
              </div>
            </div>
          )}

          {bannerError && (
            <div className="banner c-crit" role="alert">
              <AlertTriangle size={14} aria-hidden="true" />
              <p className="xs">{bannerError}</p>
            </div>
          )}
        </form>
      )}
    </Modal>
  );
}
