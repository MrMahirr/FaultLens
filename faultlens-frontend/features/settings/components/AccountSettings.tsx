"use client";

import { useState, useEffect } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { Save, Shield } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useProfileQuery, useUpdateProfileMutation } from "@/features/auth/api/useProfile";
import type { UpdateProfileRequest } from "@/features/auth/api/authApi";
import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { EmailVerificationStatus } from "./EmailVerificationStatus";

export function AccountSettings() {
  const t = useTranslations("settings.account");
  const user = useAuthStore((state) => state.user);
  const updateUser = useAuthStore((state) => state.updateUser);

  const profileQuery = useProfileQuery();
  const updateProfileMutation = useUpdateProfileMutation();

  const savedUsername = profileQuery.data?.username ?? user?.username ?? "";
  const savedEmail = profileQuery.data?.email ?? user?.email ?? "";
  const emailVerified = Boolean(profileQuery.data?.emailVerified);

  // User edits; null falls back to the latest server/store value without setState-in-effect.
  const [draftUsername, setDraftUsername] = useState<string | null>(null);
  const [draftEmail, setDraftEmail] = useState<string | null>(null);
  const [profileCurrentPassword, setProfileCurrentPassword] = useState("");

  const username = draftUsername ?? savedUsername;
  const email = draftEmail ?? savedEmail;
  const isProfileLoading = profileQuery.isLoading;

  // Password state
  const [currentPassword, setCurrentPassword] = useState("");
  const [newPassword, setNewPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [isPasswordSaving, setIsPasswordSaving] = useState(false);

  // Keep the auth store aligned with the fetched profile (if the API is unavailable, store values remain).
  useEffect(() => {
    const profile = profileQuery.data;
    if (profile) {
      updateUser({ username: profile.username, email: profile.email ?? undefined });
    }
  }, [profileQuery.data, updateUser]);

  const emailChanged = email.trim().toLowerCase() !== savedEmail.trim().toLowerCase();

  const handleSaveProfile = async () => {
    if (emailChanged && !profileCurrentPassword) {
      toast.error(t("emailChangePasswordRequired"));
      return;
    }
    try {
      const payload: UpdateProfileRequest = {
        username,
        email,
        ...(emailChanged ? { currentPassword: profileCurrentPassword } : {}),
      };
      await updateProfileMutation.mutateAsync(payload);
      setDraftUsername(null);
      setDraftEmail(null);
      setProfileCurrentPassword("");
      toast.success(t("profileSaved"));
    } catch (err) {
      const code = getApiErrorCode(err);
      if (code === "LOGIN_LOCKED") {
        toast.error(t("emailChangeLocked"));
      } else if (code === "CURRENT_PASSWORD_REQUIRED") {
        toast.error(t("emailChangePasswordRequired"));
      } else {
        toast.error(getApiErrorMessage(err, t("profileFailed")));
      }
    }
  };

  const handleSavePassword = async () => {
    setIsPasswordSaving(true);
    try {
      const response = await apiClient.put(Endpoints.AUTH.CHANGE_PASSWORD, {
        current_password: currentPassword,
        new_password: newPassword,
      });
      // Backend returns a fresh token after a password change
      const fresh = response.data?.data;
      const { user: currentUser, login } = useAuthStore.getState();
      if (fresh?.token && currentUser) {
        login(fresh.token, { ...currentUser, mustChangePassword: false });
      }
      setCurrentPassword("");
      setNewPassword("");
      setConfirmPassword("");
      toast.success(t("passwordSaved"));
    } catch (err) {
      toast.error(getApiErrorMessage(err, t("passwordFailed")));
    } finally {
      setIsPasswordSaving(false);
    }
  };

  const passwordTooShort = newPassword.length > 0 && newPassword.length < 8;
  const mismatch = !!newPassword && !!confirmPassword && newPassword !== confirmPassword;

  return (
    <div className="stack gap-4">
      <header>
        <h2 className="h2">{t("title")}</h2>
        <p className="small t3 mt-1">{t("subtitle")}</p>
      </header>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <form
          className="card"
          aria-labelledby="profile-title"
          onSubmit={(e) => {
            e.preventDefault();
            void handleSaveProfile();
          }}
        >
          <div className="panel-h">
            <h3 id="profile-title" className="h3">
              {t("profile")}
            </h3>
          </div>
          <div className="p-4 stack gap-4">
            {isProfileLoading ? (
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
                  onChange={(e) => setDraftUsername(e.target.value)}
                />
                <div className="stack gap-2">
                  <Input
                    label={t("email")}
                    type="email"
                    autoComplete="email"
                    value={email}
                    onChange={(e) => setDraftEmail(e.target.value)}
                  />
                  {savedEmail && !emailChanged && (
                    <EmailVerificationStatus verified={emailVerified} />
                  )}
                </div>

                {emailChanged && (
                  <PasswordInput
                    label={t("emailChangePassword")}
                    hint={t("emailChangePasswordHint")}
                    autoComplete="current-password"
                    required
                    value={profileCurrentPassword}
                    onChange={(e) => setProfileCurrentPassword(e.target.value)}
                  />
                )}

                <div>
                  <Button
                    type="submit"
                    variant="primary"
                    loading={updateProfileMutation.isPending}
                    disabled={emailChanged && !profileCurrentPassword}
                    icon={<Save size={15} aria-hidden="true" />}
                  >
                    {t("saveProfile")}
                  </Button>
                </div>
              </>
            )}
          </div>
        </form>

        <form
          className="card"
          aria-labelledby="security-title"
          onSubmit={(e) => {
            e.preventDefault();
            void handleSavePassword();
          }}
        >
          <div className="panel-h">
            <h3 id="security-title" className="h3 row">
              <Shield size={15} className="t3" aria-hidden="true" />
              {t("security")}
            </h3>
          </div>
          <div className="p-4 stack gap-4">
            {/* Hidden username helps password managers pair the new password with the account. */}
            <input type="text" autoComplete="username" value={username} readOnly hidden />
            <Input
              label={t("currentPassword")}
              type="password"
              autoComplete="current-password"
              value={currentPassword}
              onChange={(e) => setCurrentPassword(e.target.value)}
            />
            <Input
              label={t("newPassword")}
              type="password"
              autoComplete="new-password"
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              error={passwordTooShort ? t("passwordTooShort") : undefined}
            />
            <Input
              label={t("confirmPassword")}
              type="password"
              autoComplete="new-password"
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              error={mismatch ? t("passwordMismatch") : undefined}
            />
            <div>
              <Button
                type="submit"
                variant="primary"
                loading={isPasswordSaving}
                disabled={
                  !currentPassword || newPassword.length < 8 || newPassword !== confirmPassword
                }
              >
                {t("savePassword")}
              </Button>
            </div>
          </div>
        </form>
      </div>
    </div>
  );
}
