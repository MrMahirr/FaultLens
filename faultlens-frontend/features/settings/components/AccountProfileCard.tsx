"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle, Clock, Info, Save, User, X } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import {
  useCancelPendingEmailMutation,
  useUpdateProfileMutation,
} from "@/features/auth/api/useProfile";
import type { ProfileResponse, UpdateProfileRequest } from "@/features/auth/api/authApi";
import {
  getApiErrorCode,
  getApiErrorMessage,
  getApiErrorStatus,
  getApiRetryAfterSeconds,
} from "@/shared/api/errors";
import { isReservedUsername } from "@/features/auth/lib/validation";
import { EmailVerificationStatus } from "./EmailVerificationStatus";

interface AccountProfileCardProps {
  profile: ProfileResponse | undefined;
  fallbackUsername: string;
  fallbackEmail: string;
  isLoading: boolean;
}

/**
 * Personal details card: username, e-mail with verification badge, pending e-mail change banner
 * with cancellation, and passwordless e-mail change guard linking to the Password section.
 */
export function AccountProfileCard({
  profile,
  fallbackUsername,
  fallbackEmail,
  isLoading,
}: AccountProfileCardProps) {
  const t = useTranslations("settings.account");
  const updateProfileMutation = useUpdateProfileMutation();
  const cancelPendingMutation = useCancelPendingEmailMutation();

  const savedUsername = profile?.username ?? fallbackUsername;
  const savedEmail = profile?.email ?? fallbackEmail;
  const emailVerified = Boolean(profile?.emailVerified);
  const hasPassword = profile?.hasPassword ?? true;
  const pendingEmail = profile?.emailPending ?? null;

  // User edits; null falls back to latest server/store value without setState-in-effect.
  const [draftUsername, setDraftUsername] = useState<string | null>(null);
  const [draftEmail, setDraftEmail] = useState<string | null>(null);
  const [currentPassword, setCurrentPassword] = useState("");
  const [usernameError, setUsernameError] = useState<string | null>(null);
  const [emailError, setEmailError] = useState<string | null>(null);
  const [passwordError, setPasswordError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);

  const username = draftUsername ?? savedUsername;
  const email = hasPassword ? (draftEmail ?? savedEmail) : savedEmail;
  const trimmedUsername = username.trim();
  const usernameChanged = trimmedUsername.toLowerCase() !== savedUsername.trim().toLowerCase();
  const emailChanged =
    hasPassword && email.trim().toLowerCase() !== savedEmail.trim().toLowerCase();

  const handleSave = async () => {
    setUsernameError(null);
    setEmailError(null);
    setPasswordError(null);
    setFormError(null);

    if (emailChanged && !currentPassword) {
      setPasswordError(t("emailChangePasswordRequired"));
      return;
    }

    if (usernameChanged && isReservedUsername(trimmedUsername.toLowerCase())) {
      setUsernameError(t("usernameReserved"));
      return;
    }

    try {
      const payload: UpdateProfileRequest = {
        ...(usernameChanged ? { username: trimmedUsername } : {}),
        ...(emailChanged ? { email: email.trim(), currentPassword } : {}),
      };
      const updated = await updateProfileMutation.mutateAsync(payload);
      setDraftUsername(null);
      setDraftEmail(null);
      setCurrentPassword("");
      setUsernameError(null);
      setEmailError(null);
      setPasswordError(null);
      setFormError(null);

      if (emailChanged && updated.emailPending) {
        toast.success(t("emailChangeRequested", { email: updated.emailPending }));
      } else {
        toast.success(t("profileSaved"));
      }
    } catch (err) {
      const code = getApiErrorCode(err);
      const retryAfter = getApiRetryAfterSeconds(err);
      if (getApiErrorStatus(err) === 429 || code === "RATE_LIMITED") {
        setFormError(
          retryAfter !== undefined
            ? t("emailChangeRateLimitedRetryAfter", { seconds: retryAfter })
            : t("emailChangeRateLimited"),
        );
      } else if (code === "LOGIN_LOCKED") {
        setFormError(t("emailChangeLocked"));
      } else if (code === "CURRENT_PASSWORD_REQUIRED") {
        setPasswordError(t("emailChangePasswordRequired"));
      } else if (code === "INVALID_CURRENT_PASSWORD") {
        setPasswordError(t("emailChangeInvalidPassword"));
      } else if (code === "PASSWORD_REQUIRED") {
        setEmailError(t("emailChangePasswordless"));
      } else if (code === "EMAIL_TAKEN") {
        setEmailError(t("emailTaken"));
      } else if (code === "USERNAME_TAKEN") {
        setUsernameError(t("usernameTaken"));
      } else if (code === "RESERVED_USERNAME") {
        setUsernameError(t("usernameReserved"));
      } else if (code === "INVALID_USERNAME") {
        setUsernameError(t("usernameInvalid"));
      } else {
        // Only unmapped errors reach the banner; every mapped code already has its own field message.
        setFormError(t("profileFailed"));
      }
    }
  };

  const handleCancelPending = async () => {
    setFormError(null);
    try {
      await cancelPendingMutation.mutateAsync();
      toast.success(t("emailPendingCancelled"));
    } catch (err) {
      toast.error(getApiErrorMessage(err, t("emailPendingCancelFailed")));
    }
  };

  return (
    <form
      className="card"
      aria-labelledby="profile-title"
      onSubmit={(e) => {
        e.preventDefault();
        void handleSave();
      }}
    >
      <div className="panel-h">
        <h3 id="profile-title" className="h3 row">
          <User size={15} className="t3" aria-hidden="true" />
          {t("profile")}
        </h3>
      </div>

      <div className="p-4 stack gap-4">
        {isLoading ? (
          <div className="stack" aria-hidden="true">
            <div className="skel h-[58px]" />
            <div className="skel h-[58px]" />
          </div>
        ) : (
          <>
            <Input
              label={t("username")}
              autoComplete="username"
              value={username}
              error={usernameError ?? undefined}
              onChange={(e) => {
                setDraftUsername(e.target.value);
                setUsernameError(null);
                setFormError(null);
              }}
            />

            <div className="stack gap-2">
              <Input
                label={t("email")}
                type="email"
                autoComplete="email"
                value={email}
                disabled={!hasPassword}
                error={emailError ?? undefined}
                onChange={(e) => {
                  setDraftEmail(e.target.value);
                  setEmailError(null);
                  setPasswordError(null);
                  setFormError(null);
                }}
              />

              {!hasPassword && (
                <div className="banner c-info">
                  <Info size={14} aria-hidden="true" />
                  <p className="xs t2">
                    {t("emailChangePasswordless")}{" "}
                    <a href="#account-password" className="link font-medium">
                      {t("emailChangePasswordlessLink")}
                    </a>
                  </p>
                </div>
              )}

              {savedEmail && !emailChanged && <EmailVerificationStatus verified={emailVerified} />}

              {pendingEmail && (
                <div className="banner c-warn" role="status" aria-live="polite">
                  <Clock size={14} aria-hidden="true" />
                  <div className="flex-1 min-w-0 stack gap-2">
                    <p className="xs t2 break-words">
                      {t("emailPendingMessage", { email: pendingEmail })}
                    </p>
                    <div>
                      <Button
                        type="button"
                        variant="secondary"
                        size="sm"
                        loading={cancelPendingMutation.isPending}
                        icon={<X size={13} aria-hidden="true" />}
                        onClick={() => void handleCancelPending()}
                      >
                        {t("emailPendingCancel")}
                      </Button>
                    </div>
                  </div>
                </div>
              )}
            </div>

            {emailChanged && (
              <PasswordInput
                label={t("emailChangePassword")}
                hint={t("emailChangePasswordHint")}
                autoComplete="current-password"
                required
                value={currentPassword}
                error={passwordError ?? undefined}
                onChange={(e) => {
                  setCurrentPassword(e.target.value);
                  setPasswordError(null);
                  setFormError(null);
                }}
              />
            )}

            {formError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p className="xs">{formError}</p>
              </div>
            )}

            <div>
              <Button
                type="submit"
                variant="primary"
                loading={updateProfileMutation.isPending}
                disabled={emailChanged && !currentPassword}
                icon={<Save size={15} aria-hidden="true" />}
              >
                {t("saveProfile")}
              </Button>
            </div>
          </>
        )}
      </div>
    </form>
  );
}
